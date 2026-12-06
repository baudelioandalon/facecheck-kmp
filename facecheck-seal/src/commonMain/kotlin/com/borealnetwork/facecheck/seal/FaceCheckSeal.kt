package com.borealnetwork.facecheck.seal

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SealJwk(
    val kid: String,
    val kty: String,
    val crv: String,
    val alg: String = "EdDSA",
    val x: String,
)

@Serializable
data class SealJwksDocument(
    val keys: List<SealJwk> = emptyList(),
)

@Serializable
data class SealAllowedBindings(
    val androidPackages: List<String> = emptyList(),
    val iosBundles: List<String> = emptyList(),
    val webOrigins: List<String> = emptyList(),
)

@Serializable
data class LoaderSealClaims(
    val iss: String = "",
    val sub: String = "",
    val companyId: String? = null,
    val billingMode: String = "",
    val biometricLink: String = "",
    val allowedBindings: SealAllowedBindings = SealAllowedBindings(),
    val displayMode: String = "double_layer",
    val revocationEpoch: Int = 1,
    val iat: Long = 0L,
    val exp: Long = 0L,
)

@Serializable
data class SealHeader(
    val alg: String = "",
    val typ: String = "",
    val kid: String = "",
)

@Serializable
private data class IssueSealAuthorityResponse(
    val sealToken: String? = null,
    val expiresAt: String? = null,
    val claims: LoaderSealClaims? = null,
)

sealed interface SealVerificationState {
    data object Hidden : SealVerificationState

    data class Verified(
        val claims: LoaderSealClaims,
        val fromCache: Boolean,
        val offlineGrace: Boolean,
    ) : SealVerificationState
}

fun interface Ed25519SignatureVerifier {
    fun verify(signingInput: ByteArray, signature: ByteArray, publicKey: ByteArray): Boolean
}

internal expect fun platformEd25519Verify(
    signingInput: ByteArray,
    signature: ByteArray,
    publicKey: ByteArray,
): Boolean

private val sealJson = Json {
    ignoreUnknownKeys = true
}

internal fun base64UrlDecode(input: String): ByteArray? {
    val clean = input.trim().replace("-", "+").replace("_", "/")
    if (clean.isEmpty()) return null
    val padLen = (4 - (clean.length % 4)) % 4
    val padded = clean + "=".repeat(padLen)
    return decodeStandardBase64(padded)
}

private fun decodeStandardBase64(s: String): ByteArray? {
    if (s.length % 4 != 0) return null
    val out = ByteArray((s.length / 4) * 3)
    var outIndex = 0
    var i = 0
    while (i < s.length) {
        val c0 = base64CharValue(s[i])
        val c1 = base64CharValue(s[i + 1])
        val p2 = s[i + 2] == '='
        val p3 = s[i + 3] == '='
        val c2 = if (p2) 0 else base64CharValue(s[i + 2])
        val c3 = if (p3) 0 else base64CharValue(s[i + 3])
        if (c0 < 0 || c1 < 0 || (!p2 && c2 < 0) || (!p3 && c3 < 0)) return null
        val triple = (c0 shl 18) or (c1 shl 12) or (c2 shl 6) or c3
        out[outIndex++] = ((triple shr 16) and 0xFF).toByte()
        if (!p2) out[outIndex++] = ((triple shr 8) and 0xFF).toByte()
        if (!p3) out[outIndex++] = (triple and 0xFF).toByte()
        i += 4
    }
    return out.copyOf(outIndex)
}

private fun base64CharValue(ch: Char): Int = when (ch) {
    in 'A'..'Z' -> ch - 'A'
    in 'a'..'z' -> ch - 'a' + 26
    in '0'..'9' -> ch - '0' + 52
    '+' -> 62
    '/' -> 63
    else -> -1
}

/**
 * Verifies an Ed25519 JWS (`alg = EdDSA`) issued by FaceCheck Seal Authority against JWKS.
 * Fails closed (`null`) on billing/biometric denial, tampering, revocation, expiry, or unbound targets.
 */
object FaceCheckSealVerifier {
    fun verify(
        token: String,
        jwks: SealJwksDocument,
        expectedAppId: String? = null,
        packageName: String? = null,
        bundleId: String? = null,
        webOrigin: String? = null,
        minRevocationEpoch: Int? = null,
        nowEpochSeconds: Long,
        offlineGraceSeconds: Long = 0L,
        signatureVerifier: Ed25519SignatureVerifier = Ed25519SignatureVerifier(::platformEd25519Verify),
    ): LoaderSealClaims? {
        val parts = token.split(".")
        if (parts.size != 3) return null

        val headerBytes = base64UrlDecode(parts[0]) ?: return null
        val payloadBytes = base64UrlDecode(parts[1]) ?: return null
        val signature = base64UrlDecode(parts[2]) ?: return null
        if (signature.size != 64) return null

        val header = runCatching {
            sealJson.decodeFromString<SealHeader>(headerBytes.decodeToString())
        }.getOrNull() ?: return null
        if (header.alg != "EdDSA") return null

        val jwk = jwks.keys.firstOrNull { key ->
            (header.kid.isBlank() || key.kid == header.kid) && key.kty == "OKP" && key.crv == "Ed25519"
        } ?: return null

        val rawPublicKey = base64UrlDecode(jwk.x) ?: return null
        if (rawPublicKey.size != 32) return null

        val signingInput = "${parts[0]}.${parts[1]}".encodeToByteArray()
        val sigOk = runCatching {
            signatureVerifier.verify(signingInput, signature, rawPublicKey)
        }.getOrDefault(false)
        if (!sigOk) return null

        val claims = runCatching {
            sealJson.decodeFromString<LoaderSealClaims>(payloadBytes.decodeToString())
        }.getOrNull() ?: return null

        if (claims.billingMode != "addon_paid" && claims.billingMode != "allen_internal_exempt") return null
        if (!expectedAppId.isNullOrBlank() && claims.sub != expectedAppId) return null
        if (minRevocationEpoch != null && claims.revocationEpoch < minRevocationEpoch) return null
        if (claims.exp + offlineGraceSeconds <= nowEpochSeconds) return null

        if (!packageName.isNullOrBlank()) {
            val normalized = packageName.trim().lowercase()
            if (claims.allowedBindings.androidPackages.none { it.trim().lowercase() == normalized }) return null
        }
        if (!bundleId.isNullOrBlank()) {
            val normalized = bundleId.trim().lowercase()
            if (claims.allowedBindings.iosBundles.none { it.trim().lowercase() == normalized }) return null
        }
        if (!webOrigin.isNullOrBlank()) {
            val normalized = webOrigin.trim().lowercase()
            if (claims.allowedBindings.webOrigins.none { it.trim().lowercase() == normalized }) return null
        }

        return claims
    }
}

/**
 * Lightweight fails-closed client for fetching and validating FaceCheck Seals.
 * Never blocks or throws into the host app's launch pipeline.
 */
class FaceCheckSealClient(
    private val appId: String,
    private val authorityBaseUrl: String,
    private val apiKey: String,
    private val httpClient: HttpClient,
    private val packageName: String? = null,
    private val bundleId: String? = null,
    private val clockEpochSeconds: () -> Long,
) {
    private var cachedToken: String? = null
    private var cachedJwks: SealJwksDocument? = null

    suspend fun verifyActiveSeal(offlineGraceSeconds: Long = 24L * 3600L): SealVerificationState {
        return runCatching {
            val base = authorityBaseUrl.trimEnd('/')
            val issueResp = httpClient.post("$base/v1/seal/issue") {
                contentType(ContentType.Application.Json)
                header("Authorization", "Bearer $apiKey")
            }
            if (!issueResp.status.isSuccess()) {
                return@runCatching SealVerificationState.Hidden
            }

            val parsedIssue = sealJson.decodeFromString<IssueSealAuthorityResponse>(issueResp.bodyAsText())
            val token = parsedIssue.sealToken
            if (token.isNullOrBlank()) {
                cachedToken = null
                return@runCatching SealVerificationState.Hidden
            }

            val jwks = cachedJwks ?: run {
                val jwksResp = httpClient.get("$base/v1/seal/jwks.json")
                if (!jwksResp.status.isSuccess()) return@run null
                sealJson.decodeFromString<SealJwksDocument>(jwksResp.bodyAsText())
            } ?: return@runCatching fallbackFromCache(offlineGraceSeconds)

            val claims = FaceCheckSealVerifier.verify(
                token = token,
                jwks = jwks,
                expectedAppId = appId,
                packageName = packageName,
                bundleId = bundleId,
                nowEpochSeconds = clockEpochSeconds(),
            ) ?: return@runCatching SealVerificationState.Hidden

            cachedToken = token
            cachedJwks = jwks
            SealVerificationState.Verified(
                claims = claims,
                fromCache = false,
                offlineGrace = false,
            )
        }.getOrElse {
            fallbackFromCache(offlineGraceSeconds)
        }
    }

    private fun fallbackFromCache(offlineGraceSeconds: Long): SealVerificationState {
        val token = cachedToken ?: return SealVerificationState.Hidden
        val jwks = cachedJwks ?: return SealVerificationState.Hidden
        val now = clockEpochSeconds()
        val strict = FaceCheckSealVerifier.verify(
            token = token,
            jwks = jwks,
            expectedAppId = appId,
            packageName = packageName,
            bundleId = bundleId,
            nowEpochSeconds = now,
        )
        if (strict != null) {
            return SealVerificationState.Verified(strict, fromCache = true, offlineGrace = false)
        }
        val grace = FaceCheckSealVerifier.verify(
            token = token,
            jwks = jwks,
            expectedAppId = appId,
            packageName = packageName,
            bundleId = bundleId,
            nowEpochSeconds = now,
            offlineGraceSeconds = offlineGraceSeconds,
        ) ?: return SealVerificationState.Hidden
        return SealVerificationState.Verified(grace, fromCache = true, offlineGrace = true)
    }
}
