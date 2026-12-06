package com.borealnetwork.facecheck.net

import com.borealnetwork.facecheck.FaceCheckConfig
import com.borealnetwork.facecheck.FaceCheckLogOperation
import com.borealnetwork.facecheck.FaceCheckLogger
import com.borealnetwork.facecheck.internal.sha256Hex
import com.borealnetwork.facecheck.isValidSubjectId
import com.borealnetwork.facecheck.liveness.CapturedEvidenceBundle
import com.borealnetwork.facecheck.liveness.LivenessSessionDescriptor
import com.borealnetwork.facecheck.liveness.LivenessSessionWire
import com.borealnetwork.facecheck.liveness.ServerChallenge
import com.borealnetwork.facecheck.model.BranchBootstrap
import com.borealnetwork.facecheck.model.BranchCheckInResult
import com.borealnetwork.facecheck.model.CompareWith
import com.borealnetwork.facecheck.model.FaceCheckBranding
import com.borealnetwork.facecheck.model.FaceCheckBrandingOverride
import com.borealnetwork.facecheck.model.DocumentCapturePolicy
import com.borealnetwork.facecheck.model.EnrollResult
import com.borealnetwork.facecheck.model.FaceCheckErrorCode
import com.borealnetwork.facecheck.model.FaceCheckException
import com.borealnetwork.facecheck.model.IdentityDocument
import com.borealnetwork.facecheck.model.IneFrontValidationResult
import com.borealnetwork.facecheck.model.LocationContext
import com.borealnetwork.facecheck.model.ModelProfileCatalog
import com.borealnetwork.facecheck.model.VerifyResult
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.forms.formData
import io.ktor.client.request.forms.submitFormWithBinaryData
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.delay
import kotlinx.datetime.Clock
import kotlinx.datetime.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.pow
import kotlin.random.Random

/**
 * The HTTP client for the FaceCheck inference endpoints.
 *
 * Two calls, both `multipart/form-data`, both authenticated with the
 * `X-Api-Key` header. Everything a caller sees comes back as either a parsed
 * result or a [FaceCheckException] carrying the backend's own error code and its
 * Spanish message.
 *
 * @param engine injectable so tests drive a `MockEngine`; null uses the
 *   platform engine (OkHttp on Android, Darwin on iOS) picked up from the
 *   classpath.
 * @param sleep injectable so retry tests do not actually wait.
 */
internal class FaceCheckApi(
    private val config: FaceCheckConfig,
    engine: HttpClientEngine? = null,
    private val random: Random = Random.Default,
    private val sleep: suspend (Long) -> Unit = { delay(it) },
    initialEncryptionKey: RequestEncryptionKey? = null,
    private val encryptPayload: (ByteArray, RequestEncryptionKey) -> EncryptedEnvelope =
        RequestEncryption::encrypt,
    private val nowEpochMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : FaceCheckBackend {
    private val apiKeyFingerprint: String = sha256Hex(config.apiKey.encodeToByteArray()).take(8)
    private var cachedEncryptionKey: RequestEncryptionKey? = initialEncryptionKey
    private var cachedBranding: FaceCheckBranding? = null
    private var cachedBrandingAtEpochMs: Long? = null

    private val json = Json {
        // A backend that starts returning one more field must not break apps
        // already in the field; there is no update path for a shipped SDK.
        ignoreUnknownKeys = true
        isLenient = true
        explicitNulls = false
    }

    private val client: HttpClient = run {
        val configure: io.ktor.client.HttpClientConfig<*>.() -> Unit = {
            install(HttpTimeout) {
                requestTimeoutMillis = config.requestTimeoutMs
                connectTimeoutMillis = config.connectTimeoutMs
                socketTimeoutMillis = config.socketTimeoutMs
            }
            // Status codes are the SDK's own business: a 404 from /verify is
            // NOT_ENROLLED, which is a result the caller handles, not a crash.
            expectSuccess = false
        }
        if (engine != null) HttpClient(engine, configure) else HttpClient(configure)
    }

    /**
     * `POST /enroll`.
     *
     * [grant] is the integrator backend's signed authorisation to enrol this
     * subject; the backend demands one for `lk_live_` keys. It is never logged:
     * it is a bearer credential for one enrollment.
     *
     * [overwrite] maps to the backend's `overwrite` flag. Setting it is not by
     * itself authority to replace a stored face — the backend also requires
     * [selfie] to match the template already on file, because the API key ships
     * inside the tenant's app and cannot be treated as a secret.
     */
    override suspend fun enroll(
        subjectId: String,
        selfie: ByteArray,
        ine: ByteArray?,
        grant: String?,
        overwrite: Boolean,
    ): EnrollResult {
        requireValidSubjectId(subjectId)
        FaceCheckLogger.info { "operation=enroll request=started" }
        return post(ENROLL_PATH, FaceCheckLogOperation.ENROLL) {
            append("subjectId", subjectId)
            if (grant != null) append("grant", grant)
            if (overwrite) append("overwrite", "true")
            appendImage("selfie", selfie)
            if (ine != null) appendImage("ine", ine)
        }
    }

    override suspend fun attachIdentityDocument(
        subjectId: String,
        document: IdentityDocument,
        location: LocationContext,
        grant: String?,
    ): EnrollResult {
        requireValidSubjectId(subjectId)
        FaceCheckLogger.info { "operation=ine_attachment request=started" }
        return post(ATTACH_INE_PATH, FaceCheckLogOperation.INE_ATTACHMENT) {
            append("subjectId", subjectId)
            append("locationContext", json.encodeToString(location))
            if (grant != null) append("grant", grant)
            appendImage("ineFront", document.front, filename = "ineFront.jpg")
            appendImage("ineBack", document.back, filename = "ineBack.jpg")
        }
    }

    override suspend fun validateIneFront(
        subjectId: String,
        front: ByteArray,
    ): IneFrontValidationResult {
        requireValidSubjectId(subjectId)
        FaceCheckLogger.info { "operation=ine_validation request=started" }
        return post(VALIDATE_INE_FRONT_PATH, FaceCheckLogOperation.INE_ATTACHMENT) {
            append("subjectId", subjectId)
            appendImage("ineFront", front, filename = "ineFront.jpg")
        }
    }

    /**
     * `POST /verify`.
     *
     * The response carries normalized comparison values and no tenant threshold
     * or biometric template; see [VerifyResult].
     */
    override suspend fun verify(
        subjectId: String,
        selfie: ByteArray,
        compareWith: CompareWith,
    ): VerifyResult {
        requireValidSubjectId(subjectId)
        FaceCheckLogger.info { "operation=verify request=started" }
        return post(VERIFY_PATH, FaceCheckLogOperation.VERIFY) {
            append("subjectId", subjectId)
            append("compareWith", compareWith.wire)
            appendImage("selfie", selfie)
        }
    }

    override suspend fun getEnrollmentModelProfiles(): ModelProfileCatalog =
        getJson("modelProfiles?operation=enroll", FaceCheckLogOperation.MODEL_PROFILES)

    override suspend fun warmupEncryptionKey() {
        requestEncryptionKey()
    }

    override suspend fun getBranding(
        refresh: Boolean,
        override: FaceCheckBrandingOverride?,
    ): FaceCheckBranding {
        val now = nowEpochMs()
        val cachedAt = cachedBrandingAtEpochMs
        val cacheAge = cachedAt?.let { now - it }
        val freshCached = cachedBranding?.takeIf {
            !refresh && cacheAge != null && cacheAge in 0 until BRANDING_CACHE_TTL_MS
        }
        val canonical = freshCached
            ?: getJson<FaceCheckBranding>(BRANDING_PATH, FaceCheckLogOperation.BRANDING)
                .also {
                    cachedBranding = it
                    cachedBrandingAtEpochMs = nowEpochMs()
                }
        return canonical.withOverride(override ?: config.brandingOverride)
    }

    override suspend fun createLivenessSession(
        operation: String,
        subjectId: String,
        requestedModelProfileId: String?,
        requestedDocumentPolicy: DocumentCapturePolicy,
        location: LocationContext,
    ): LivenessSessionDescriptor {
        requireValidSubjectId(subjectId)
        val normalizedOperation = operation.trim().lowercase()
        if (normalizedOperation !in setOf("enroll", "verify")) {
            throw FaceCheckException(
                code = FaceCheckErrorCode.INVALID_CONFIG,
                message = "operation debe ser enroll o verify.",
            )
        }

        val request = LivenessSessionRequest(
            operation = normalizedOperation,
            subjectId = subjectId,
            protocolVersion = ACTIVE_LIVENESS_PROTOCOL,
            sdk = SdkDescriptor(platform = PlatformClientInfo.platform, version = SDK_VERSION),
            locationContext = location,
            requestedModelProfileId = requestedModelProfileId?.takeIf { it.isNotBlank() },
            requestedDocumentPolicy = requestedDocumentPolicy,
        )
        val wire = postJsonWithoutRetry<LivenessSessionWire>(
            path = LIVENESS_SESSIONS_PATH,
            body = json.encodeToString(request),
            operation = FaceCheckLogOperation.LIVENESS_SESSION,
        )
        val challenges = wire.challengePlan.map { item ->
            ServerChallenge.fromWire(item) ?: throw FaceCheckException(
                code = FaceCheckErrorCode.INVALID_RESPONSE,
                message = "El servidor devolvió un reto de vida no soportado.",
            )
        }
        return LivenessSessionDescriptor(
            sessionId = wire.sessionId,
            subjectId = subjectId,
            operation = normalizedOperation,
            expiresAt = wire.expiresAt,
            modelProfile = wire.modelProfile,
            protocolVersion = wire.protocolVersion,
            challengePlan = challenges,
            capturePolicy = wire.capturePolicy,
            documentCapturePolicy = wire.documentCapturePolicy,
        )
    }

    override suspend fun enroll(
        session: LivenessSessionDescriptor,
        evidence: CapturedEvidenceBundle,
        grant: String?,
        overwrite: Boolean,
        ine: ByteArray?,
        alias: String?,
    ): EnrollResult {
        requireSession(session, operation = "enroll")
        FaceCheckLogger.info { "operation=enroll request=started" }
        val cleanAlias = alias?.trim()?.takeIf { it.isNotEmpty() }
        return post(ENROLL_PATH, FaceCheckLogOperation.ENROLL) {
            append("subjectId", session.subjectId)
            append("livenessSessionId", session.sessionId)
            append("modelProfileId", session.modelProfileId)
            append("evidenceManifest", evidence.toManifestJson())
            if (cleanAlias != null) append("alias", cleanAlias)
            if (grant != null) append("grant", grant)
            if (overwrite) append("overwrite", "true")
            evidence.images.forEachIndexed { index, item ->
                appendImage("evidence_$index", item.jpeg.bytes, filename = "evidence_$index.jpg")
            }
            if (ine != null) appendImage("ine", ine)
        }
    }

    override suspend fun verify(
        session: LivenessSessionDescriptor,
        evidence: CapturedEvidenceBundle,
        compareWith: CompareWith,
    ): VerifyResult {
        requireSession(session, operation = "verify")
        FaceCheckLogger.info { "operation=verify request=started" }
        return post(VERIFY_PATH, FaceCheckLogOperation.VERIFY) {
            append("subjectId", session.subjectId)
            append("livenessSessionId", session.sessionId)
            append("evidenceManifest", evidence.toManifestJson())
            append("compareWith", compareWith.wire)
            evidence.images.forEachIndexed { index, item ->
                appendImage("evidence_$index", item.jpeg.bytes, filename = "evidence_$index.jpg")
            }
        }
    }

    override suspend fun branchBootstrap(): BranchBootstrap =
        getJson(BRANCH_BOOTSTRAP_PATH, FaceCheckLogOperation.BRANCH_BOOTSTRAP)

    override suspend fun checkIn(
        image: ByteArray,
        location: LocationContext?,
        deviceId: String?,
    ): BranchCheckInResult {
        FaceCheckLogger.info { "operation=checkin request=started" }
        val extraHeaders = if (!deviceId.isNullOrBlank()) {
            mapOf("X-FaceCheck-Device-Id" to deviceId.trim())
        } else {
            emptyMap()
        }
        return post(CHECKIN_PATH, FaceCheckLogOperation.CHECKIN, extraHeaders = extraHeaders) {
            if (location != null) append("locationContext", json.encodeToString(location))
            appendImage("image", image, filename = "checkin.jpg")
        }
    }

    override fun close() = client.close()

    private fun requireValidSubjectId(subjectId: String) {
        if (isValidSubjectId(subjectId)) return
        throw FaceCheckException(FaceCheckErrorCode.INVALID_SUBJECT_ID)
    }

    // --- Transport ------------------------------------------------------------

    private suspend inline fun <reified T> getJson(
        path: String,
        operation: FaceCheckLogOperation,
    ): T {
        logRequest(operation, "GET", path)
        val response = client.get(config.endpoint(path)) {
            header(authHeaderName(), config.apiKey)
            header(CLIENT_PLATFORM_HEADER, PlatformClientInfo.platform)
            header(CLIENT_SURFACE_HEADER, CLIENT_SURFACE_SDK)
            header(CLIENT_VERSION_HEADER, SDK_VERSION)
        }
        logResponse(operation, response)
        if (response.status.isSuccess()) return decodeBody(response, operation)
        val error = response.toException()
        logFailure(operation, error)
        throw error
    }

    private suspend inline fun <reified T> postJsonWithoutRetry(
        path: String,
        body: String,
        operation: FaceCheckLogOperation,
    ): T {
        val encryptionKey = requestEncryptionKey()
        val encryptedBody = json.encodeToString(
            EncryptedJsonRequest(
                keyId = encryptionKey.keyId,
                encryptedPayload = encryptPayload(body.encodeToByteArray(), encryptionKey),
            ),
        )
        logRequest(operation, "POST", path)
        val response = client.post(config.endpoint(path)) {
            header(authHeaderName(), config.apiKey)
            header(CLIENT_PLATFORM_HEADER, PlatformClientInfo.platform)
            header(CLIENT_SURFACE_HEADER, CLIENT_SURFACE_SDK)
            header(CLIENT_VERSION_HEADER, SDK_VERSION)
            contentType(ContentType.Application.Json)
            setBody(encryptedBody)
        }
        logResponse(operation, response)
        if (response.status.isSuccess()) return decodeBody(response, operation)
        val error = response.toException()
        logFailure(operation, error)
        throw error
    }

    /**
     * One multipart POST, retried on transport failures and 5xx only.
     *
     * **Never on a 4xx.** A 4xx is the backend saying the request itself is
     * wrong, and re-sending it unchanged cannot make it right — but it can do
     * real damage: `/verify` bills the tenant and counts against the subject's
     * lockout streak on every attempt, so retrying a `403` would spend three of
     * a user's five allowed failures on one tap and lock them out of their own
     * account. The narrow rule (5xx and network errors, both of which mean the
     * request may not have been processed at all) is the whole point.
     */
    private suspend inline fun <reified T> post(
        path: String,
        operation: FaceCheckLogOperation,
        extraHeaders: Map<String, String> = emptyMap(),
        crossinline parts: RequestPartCollector.() -> Unit,
    ): T {
        var attempt = 0
        var processingRetries = 0
        while (true) {
            val encryptionKey = requestEncryptionKey()
            val requestParts = RequestPartCollector().apply { parts() }
            val response = try {
                logRequest(operation, "POST", path, attempt)
                client.submitFormWithBinaryData(
                    url = config.endpoint(path),
                    formData = encryptedFormData(requestParts, encryptionKey),
                ) {
                    header(authHeaderName(), config.apiKey)
                    header(CLIENT_PLATFORM_HEADER, PlatformClientInfo.platform)
                    header(CLIENT_SURFACE_HEADER, CLIENT_SURFACE_SDK)
                    header(CLIENT_VERSION_HEADER, SDK_VERSION)
                    extraHeaders.forEach { (k, v) -> header(k, v) }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (failure: Exception) {
                // Ktor surfaces timeouts and socket errors as engine-specific
                // types; from common code the only portable discriminator is the
                // exception's own name.
                val transport = failure.asTransportFailure()
                logFailure(operation, transport)
                if (attempt < config.maxRetries) {
                    sleep(backoffMs(attempt))
                    attempt++
                    continue
                }
                throw transport
            }

            logResponse(operation, response, attempt)
            if (response.status.isSuccess()) {
                return decodeBody(response, operation)
            }

            val error = response.toException()
            logFailure(operation, error)
            if (error.code == FaceCheckErrorCode.ENCRYPTION_KEY_STALE) {
                cachedEncryptionKey = null
            }
            if (
                error.code == FaceCheckErrorCode.LIVENESS_PROCESSING &&
                config.maxRetries > 0 &&
                processingRetries < MAX_LIVENESS_PROCESSING_RETRIES
            ) {
                sleep(processingBackoffMs(processingRetries, error.retryAfterSeconds))
                processingRetries++
                continue
            }
            if (response.status.value >= HTTP_SERVER_ERROR && attempt < config.maxRetries) {
                sleep(backoffMs(attempt))
                attempt++
                continue
            }
            throw error
        }
    }

    private suspend fun requestEncryptionKey(): RequestEncryptionKey {
        cachedEncryptionKey?.let { return it }
        return getJson<RequestEncryptionKey>(
            ENCRYPTION_KEY_PATH,
            FaceCheckLogOperation.ENCRYPTION_KEY,
        ).also { cachedEncryptionKey = it }
    }

    private fun encryptedFormData(
        parts: RequestPartCollector,
        encryptionKey: RequestEncryptionKey,
    ) = formData {
        append("encryptionKeyId", encryptionKey.keyId)
        parts.fields.forEach { field ->
            append(
                field.name,
                json.encodeToString(encryptPayload(field.value.encodeToByteArray(), encryptionKey)),
            )
        }
        parts.files.forEach { file ->
            append(
                key = file.name,
                value = json.encodeToString(encryptPayload(file.bytes, encryptionKey)).encodeToByteArray(),
                headers = Headers.build {
                    append(HttpHeaders.ContentType, "application/json")
                    append(HttpHeaders.ContentDisposition, "form-data; name=\"${file.name}\"; filename=\"${file.filename}.json\"")
                },
            )
        }
    }

    private suspend inline fun <reified T> decodeBody(
        response: HttpResponse,
        operation: FaceCheckLogOperation,
    ): T {
        return try {
            val body = response.bodyAsText()
            json.decodeFromString<T>(body)
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            val invalidResponse = FaceCheckException(
                code = FaceCheckErrorCode.INVALID_RESPONSE,
                httpStatus = response.status.value,
                cause = failure,
            )
            logFailure(operation, invalidResponse)
            throw invalidResponse
        }
    }

    private fun logFailure(operation: FaceCheckLogOperation, failure: FaceCheckException) {
        FaceCheckLogger.warnFailure(
            operation = operation,
            code = failure.code,
            httpStatus = failure.httpStatus,
            retryable = failure.isRetryable,
        )
    }

    private fun logRequest(
        operation: FaceCheckLogOperation,
        method: String,
        path: String,
        attempt: Int? = null,
    ) {
        FaceCheckLogger.debug {
            "operation=${operation.wire} request=started method=$method path=$path " +
                "baseUrl=${config.normalizedBaseUrl} keySha8=$apiKeyFingerprint " +
                "attempt=${attempt ?: 0}"
        }
    }

    private fun logResponse(
        operation: FaceCheckLogOperation,
        response: HttpResponse,
        attempt: Int? = null,
    ) {
        FaceCheckLogger.debug {
            "operation=${operation.wire} response status=${response.status.value} " +
                "attempt=${attempt ?: 0}"
        }
    }

    /** Parse the `{"error":{"code","message","details"}}` envelope. */
    private suspend fun HttpResponse.toException(): FaceCheckException {
        val body = try {
            bodyAsText()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (failure: Exception) {
            ""
        }
        val envelope = runCatching { json.parseToJsonElement(body) as? JsonObject }.getOrNull()
        val error = envelope?.get("error") as? JsonObject

        val code = FaceCheckErrorCode.fromWire((error?.get("code") as? JsonPrimitive)?.content)
        val message = (error?.get("message") as? JsonPrimitive)?.content
        val details = (error?.get("details") as? JsonObject)
            ?.mapValues { (_, value) -> value.asPlainString() }
            ?.filterValues { it != null }
            ?.mapValues { (_, value) -> value!! }
            ?: emptyMap()

        return FaceCheckException(
            code = code,
            message = message?.takeIf { it.isNotBlank() } ?: code.messageEs,
            httpStatus = status.value,
            details = details,
        )
    }

    /**
     * Exponential backoff with full jitter.
     *
     * Jittered because the failure mode that matters is a warm instance dying
     * under load: without it, every client that failed together retries together
     * and re-creates the spike that took the instance down.
     */
    private fun backoffMs(attempt: Int): Long {
        // coerceAtLeast keeps the range non-empty when a caller configures a base
        // delay above the cap; nextLong would throw on an inverted range.
        val ceiling = (config.retryBaseDelayMs * 2.0.pow(attempt)).toLong()
            .coerceAtMost(MAX_BACKOFF_MS)
            .coerceAtLeast(config.retryBaseDelayMs)
        return random.nextLong(config.retryBaseDelayMs, ceiling + 1)
    }

    private fun processingBackoffMs(processingRetry: Int, retryAfterSeconds: Int?): Long {
        val suggested = retryAfterSeconds?.takeIf { it > 0 }?.toLong()?.times(1_000L)
        if (suggested != null) {
            return suggested.coerceIn(LIVENESS_PROCESSING_MIN_DELAY_MS, LIVENESS_PROCESSING_MAX_DELAY_MS)
        }
        val progressive = LIVENESS_PROCESSING_BASE_DELAY_MS + (processingRetry * 400L)
        return progressive.coerceAtMost(LIVENESS_PROCESSING_MAX_DELAY_MS)
    }

    private fun authHeaderName(): String =
        if (config.isBranchToken) BRANCH_TOKEN_HEADER else API_KEY_HEADER

    private companion object {
        const val API_KEY_HEADER = "X-Api-Key"
        const val BRANCH_TOKEN_HEADER = "X-FaceCheck-Branch-Token"
        const val CLIENT_PLATFORM_HEADER = "X-FaceCheck-Client-Platform"
        const val CLIENT_SURFACE_HEADER = "X-FaceCheck-Client-Surface"
        const val CLIENT_VERSION_HEADER = "X-FaceCheck-Client-Version"
        const val CLIENT_SURFACE_SDK = "sdk"
        const val ENROLL_PATH = "enroll"
        const val VERIFY_PATH = "verify"
        const val CHECKIN_PATH = "checkin"
        const val BRANCH_BOOTSTRAP_PATH = "branchBootstrap"
        const val ATTACH_INE_PATH = "attachIne"
        const val VALIDATE_INE_FRONT_PATH = "validateIneFront"
        const val BRANDING_PATH = "branding"
        const val ENCRYPTION_KEY_PATH = "encryptionKey"
        const val LIVENESS_SESSIONS_PATH = "livenessSessions"
        const val ACTIVE_LIVENESS_PROTOCOL = "active-liveness-v1"
        const val SDK_VERSION = "1.1.1"
        const val BRANDING_CACHE_TTL_MS = 300_000L
        const val HTTP_SERVER_ERROR = 500
        const val MAX_BACKOFF_MS = 8_000L
        const val MAX_LIVENESS_PROCESSING_RETRIES = 8
        const val LIVENESS_PROCESSING_MIN_DELAY_MS = 500L
        const val LIVENESS_PROCESSING_BASE_DELAY_MS = 1_500L
        const val LIVENESS_PROCESSING_MAX_DELAY_MS = 3_000L
    }
}

@Serializable
private data class SdkDescriptor(
    val platform: String,
    val version: String,
)

@Serializable
private data class LivenessSessionRequest(
    val operation: String,
    val subjectId: String,
    val protocolVersion: String,
    val sdk: SdkDescriptor,
    val locationContext: LocationContext,
    val requestedModelProfileId: String? = null,
    val requestedDocumentPolicy: DocumentCapturePolicy = DocumentCapturePolicy.FACE_ONLY,
)

@Serializable
private data class EvidenceManifestItem(
    val index: Int,
    val role: String,
    val width: Int,
    val height: Int,
    val sha256: String,
)

private fun CapturedEvidenceBundle.toManifestJson(): String =
    Json.encodeToString(
        images.mapIndexed { index, item ->
            EvidenceManifestItem(
                index = index,
                role = item.role.wire,
                width = item.jpeg.width,
                height = item.jpeg.height,
                sha256 = item.sha256 ?: sha256Hex(item.jpeg.bytes),
            )
        },
    )

private fun requireSession(session: LivenessSessionDescriptor, operation: String) {
    if (session.operation == operation && session.protocolVersion == "active-liveness-v1") return
    throw FaceCheckException(
        code = FaceCheckErrorCode.LIVENESS_SESSION_MISMATCH,
        message = "La sesión de liveness no coincide con esta solicitud.",
    )
}

private class RequestPartCollector {
    val fields = mutableListOf<Field>()
    val files = mutableListOf<File>()

    fun append(key: String, value: String) {
        fields += Field(key, value)
    }

    fun appendImage(field: String, bytes: ByteArray, filename: String = "$field.jpg") {
        files += File(field, bytes, filename)
    }

    data class Field(val name: String, val value: String)
    data class File(val name: String, val bytes: ByteArray, val filename: String)
}

/** Render a details value as a flat string, dropping nulls and nested objects. */
private fun JsonElement.asPlainString(): String? = when (this) {
    is JsonPrimitive -> if (this is JsonNull) null else content
    else -> null
}

/**
 * Classify a transport-layer exception without depending on engine types.
 *
 * Ktor's timeout and socket exceptions live in platform source sets, so common
 * code cannot name them. Matching on the class name is unlovely but it is the
 * only portable option, and getting it wrong only costs a slightly less precise
 * error code.
 */
private fun Exception.asTransportFailure(): FaceCheckException {
    val name = this::class.simpleName.orEmpty()
    val code = if (name.contains("Timeout", ignoreCase = true)) {
        FaceCheckErrorCode.TIMEOUT
    } else {
        FaceCheckErrorCode.NETWORK_ERROR
    }
    return FaceCheckException(code = code, cause = this)
}
