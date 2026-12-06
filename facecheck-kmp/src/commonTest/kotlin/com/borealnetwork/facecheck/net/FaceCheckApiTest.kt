package com.borealnetwork.facecheck.net

import com.borealnetwork.facecheck.FaceCheckConfig
import com.borealnetwork.facecheck.FaceCheckLogLevel
import com.borealnetwork.facecheck.FaceCheckLogger
import com.borealnetwork.facecheck.FaceCheckLogSink
import com.borealnetwork.facecheck.SubjectId
import com.borealnetwork.facecheck.model.CompareWith
import com.borealnetwork.facecheck.model.IdentityDocument
import com.borealnetwork.facecheck.model.IneModel
import com.borealnetwork.facecheck.model.FaceCheckErrorCode
import com.borealnetwork.facecheck.model.FaceCheckException
import com.borealnetwork.facecheck.model.FaceCheckBrandingOverride
import com.borealnetwork.facecheck.model.LocationContext
import com.borealnetwork.facecheck.model.IdentityDocumentStatus
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.MockRequestHandler
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.readRemaining
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.Instant
import kotlinx.io.readByteArray
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val TEST_KEY = "lk_test_a1b2c3d4e5f6g7h8"
private const val BASE_URL = "https://facecheck.example.com"

private val SELFIE = "fake-jpeg-selfie".encodeToByteArray()
private val INE = "fake-jpeg-ine".encodeToByteArray()
private val INE_FRONT = "fake-jpeg-ine-front".encodeToByteArray()
private val INE_BACK = "fake-jpeg-ine-back".encodeToByteArray()
private val FRONT_INITIAL = "front-initial-jpeg".encodeToByteArray()
private val TURN_FIRST = "turn-first-jpeg".encodeToByteArray()
private val CENTER_BETWEEN = "center-between-jpeg".encodeToByteArray()
private val TURN_SECOND = "turn-second-jpeg".encodeToByteArray()
private val FRONT_FINAL = "front-final-jpeg".encodeToByteArray()

private val FRESH_LOCATION = LocationContext(
    latitude = 19.4326,
    longitude = -99.1332,
    accuracyMeters = 35.0,
    capturedAt = Instant.parse("2026-08-14T12:00:00Z"),
)

private const val ENROLL_BODY = """
{
  "enrolled": true,
  "overwritten": false,
  "subjectId": "test_9f86d081",
  "mode": "test",
  "spoofScore": null,
  "faceQuality": {
    "imageWidth": 1080, "imageHeight": 1440,
    "faceWidth": 430, "faceHeight": 520,
    "faceRatio": 0.398, "detectorScore": 0.999,
    "sharpness": 180.5, "brightness": 131.2, "aligned": true
  },
  "ineEnrolled": false,
  "ineQuality": null,
  "documentStatus": "none",
  "modelVersion": "w600k_mbf-1"
}
"""

private const val VERIFY_BODY = """
{
  "verified": false,
  "reason": "FACE_MISMATCH",
  "message": "El rostro no coincide con el registrado.",
  "compareWith": "both",
  "checks": {
    "faceMatch": false, "ineMatch": true,
    "liveness": null, "livenessEnforced": false
  },
  "similarity": 0.61,
  "ineSimilarity": 0.77,
  "spoofScore": null,
  "faceQuality": null,
  "verificationId": "vrf_123"
}
"""

private const val MODEL_PROFILES_BODY = """
{
  "defaultProfileId": "arcface-w600k-mbf-r1",
  "profiles": [
    {
      "id": "arcface-w600k-mbf-r1",
      "rank": 1,
      "displayName": "ArcFace Mobile · Recomendado",
      "availability": "test",
      "badge": "Experimental",
      "artifactBytes": 13616099,
      "passivePadArtifactBytes": null,
      "totalArtifactBytes": 13616099
    }
  ]
}
"""

private const val BRANDING_BODY = """
{
  "version": "1.0",
  "revision": 7,
  "appName": "Empresa Demo",
  "primaryColor": "#0066CC",
  "palette": {
    "primary": "#0066CC",
    "onPrimary": "#FFFFFF",
    "background": "#0066CC",
    "onBackground": "#FFFFFF",
    "surface": "#1A75D1",
    "onSurface": "#FFFFFF",
    "outline": "#6AA5E1"
  },
  "iconUrl": null,
  "iconUrlExpiresAt": null,
  "shortMessage": "Tu identidad segura"
}
"""

private const val LIVENESS_SESSION_BODY = """
{
  "sessionId": "ls_abcdefghijklmnopqrst",
  "expiresAt": "2026-08-14T12:02:00Z",
  "modelProfile": {
    "id": "arcface-w600k-mbf-r1",
    "displayName": "ArcFace Mobile · Recomendado",
    "rank": 1
  },
  "protocolVersion": "active-liveness-v1",
  "challengePlan": ["turn_left", "turn_right"],
  "capturePolicy": {
    "visibleSteps": 3,
    "maxEvidenceImages": 5,
    "sessionTimeoutSeconds": 120
  }
}
"""

class FaceCheckApiTest {

    private fun config(maxRetries: Int = 2) = FaceCheckConfig(
        apiKey = TEST_KEY,
        baseUrl = BASE_URL,
        maxRetries = maxRetries,
    )

    /** An API whose retries never actually sleep and whose engine is scripted. */
    private fun api(maxRetries: Int = 2, handler: MockRequestHandler) = FaceCheckApi(
        config = config(maxRetries),
        engine = MockEngine(handler),
        random = Random(0),
        sleep = { /* tests do not wait out a backoff */ },
        initialEncryptionKey = RequestEncryptionKey(
            keyId = "test-key-1",
            publicKeyPem = "unused-by-test-encryptor",
        ),
        encryptPayload = { plaintext, key ->
            EncryptedEnvelope(
                version = 1,
                keyId = key.keyId,
                wrappedKey = "test-wrapped-key",
                iv = "test-iv",
                ciphertext = plaintext.decodeToString(),
                tag = "test-tag",
            )
        },
    )

    // --- Happy paths ----------------------------------------------------------

    @Test
    fun enroll_parses_the_success_envelope() = runTest {
        val api = api { respondJson(ENROLL_BODY) }

        val result = api.enroll(subjectId = "person_demo_01", selfie = SELFIE)

        assertTrue(result.enrolled)
        assertEquals("test_9f86d081", result.subjectId)
        assertFalse(result.overwritten)
        assertEquals(0.398f, result.faceQuality?.faceRatio)
        assertEquals(IdentityDocumentStatus.NONE, result.documentStatus)
        assertEquals("w600k_mbf-1", result.modelVersion)
        assertNull(result.spoofScore)
    }

    @Test
    fun verify_parses_a_negative_verdict_as_a_result_not_an_error() = runTest {
        // A face that does not match is an answer, not a failure. Throwing here
        // would force every integrator into a try/catch for the normal case.
        val api = api { respondJson(VERIFY_BODY) }

        val result = api.verify("person_demo_01", SELFIE, CompareWith.BOTH)

        assertFalse(result.verified)
        assertEquals("FACE_MISMATCH", result.reason)
        assertEquals(false, result.checks.faceMatch)
        assertEquals(true, result.checks.ineMatch)
        assertEquals(CompareWith.BOTH, result.compareWith)
        assertEquals(0.61, result.similarity)
        assertEquals(0.77, result.ineSimilarity)
        assertEquals("vrf_123", result.verificationId)
        assertEquals("El rostro no coincide con el registrado.", result.messageEs)
    }

    @Test
    fun an_unknown_field_in_the_response_does_not_break_a_shipped_app() = runTest {
        // There is no update path for an SDK already on someone's phone.
        val api = api {
            respondJson("""{"enrolled":true,"subjectId":"s1","brandNewField":42}""")
        }

        assertTrue(api.enroll("person_demo_01", SELFIE).enrolled)
    }

    // --- The request on the wire ----------------------------------------------

    @Test
    fun every_request_carries_the_api_key_header_and_the_right_url() = runTest {
        var seen: HttpRequestData? = null
        val api = api {
            seen = it
            respondJson(ENROLL_BODY)
        }

        api.enroll("person_demo_01", SELFIE)

        val request = checkNotNull(seen)
        assertEquals(HttpMethod.Post, request.method)
        assertEquals("$BASE_URL/enroll", request.url.toString())
        assertEquals(TEST_KEY, request.headers["X-Api-Key"])
        assertContains(
            request.body.contentType.toString(),
            "multipart/form-data",
        )
    }

    @Test
    fun enroll_sends_subject_id_not_email_and_the_files_the_backend_requires() = runTest {
        var body = ""
        val api = api {
            body = it.body.readAsText()
            respondJson(ENROLL_BODY)
        }

        api.enroll("person_demo_01", SELFIE, ine = INE, overwrite = true)

        assertContains(body, "subjectId")
        assertContains(body, "person_demo_01")
        assertFalse(body.contains("name=\"email\""), "legacy email part: $body")
        assertContains(body, "overwrite")
        assertContains(body, "true")
        // Both the filename and the content type are mandatory: the backend
        // treats a part with neither as absent and answers MISSING_FILE with a
        // perfectly valid image sitting in the body.
        assertContains(body, "filename=\"selfie.jpg.json\"")
        assertContains(body, "filename=\"ine.jpg.json\"")
        assertContains(body, "application/json")
        assertContains(body, SELFIE.decodeToString())
        assertContains(body, INE.decodeToString())
    }

    @Test
    fun enroll_omits_the_overwrite_flag_unless_it_was_asked_for() = runTest {
        var body = ""
        val api = api {
            body = it.body.readAsText()
            respondJson(ENROLL_BODY)
        }

        api.enroll("person_demo_01", SELFIE)

        assertFalse(body.contains("overwrite"), "unexpected overwrite part: $body")
        assertFalse(body.contains("filename=\"ine.jpg.json\""), "unexpected ine part: $body")
    }

    @Test
    fun verify_sends_the_requested_comparison() = runTest {
        var body = ""
        val api = api {
            body = it.body.readAsText()
            respondJson(VERIFY_BODY)
        }

        api.verify("person_demo_01", SELFIE, CompareWith.BOTH)

        assertContains(body, "compareWith")
        assertContains(body, "both")
    }

    @Test
    fun catalog_parses_exact_backend_artifact_bytes() = runTest {
        var seen: HttpRequestData? = null
        val api = api {
            seen = it
            respondJson(MODEL_PROFILES_BODY)
        }

        val catalog = api.getEnrollmentModelProfiles()

        assertEquals(HttpMethod.Get, checkNotNull(seen).method)
        assertEquals("$BASE_URL/modelProfiles?operation=enroll", checkNotNull(seen).url.toString())
        assertEquals(TEST_KEY, checkNotNull(seen).headers["X-Api-Key"])
        assertEquals("arcface-w600k-mbf-r1", catalog.defaultProfileId)
        assertEquals(13_616_099L, catalog.profiles.single().recognizerArtifactBytes)
        assertEquals(13_616_099L, catalog.profiles.single().totalArtifactBytes)
    }

    @Test
    fun branding_is_cached_in_memory_and_a_local_override_never_replaces_identity() = runTest {
        var requests = 0
        var seen: HttpRequestData? = null
        val api = FaceCheckApi(
            config = FaceCheckConfig(
                apiKey = TEST_KEY,
                baseUrl = BASE_URL,
                brandingOverride = FaceCheckBrandingOverride("#006400"),
            ),
            engine = MockEngine {
                requests++
                seen = it
                respondJson(BRANDING_BODY)
            },
            random = Random(0),
            sleep = {},
        )

        val first = api.getBranding()
        val cached = api.getBranding()
        val perFlow = api.getBranding(
            refresh = true,
            override = FaceCheckBrandingOverride("#CC0000"),
        )

        assertEquals(HttpMethod.Get, checkNotNull(seen).method)
        assertEquals("$BASE_URL/branding", checkNotNull(seen).url.toString())
        assertEquals(TEST_KEY, checkNotNull(seen).headers["X-Api-Key"])
        assertEquals(2, requests)
        assertEquals(first, cached)
        assertEquals("Empresa Demo", first.appName)
        assertEquals("Tu identidad segura", first.shortMessage)
        assertEquals("#006400", first.primaryColor)
        assertEquals("#CC0000", perFlow.primaryColor)
        assertEquals(7, perFlow.revision)
    }

    @Test
    fun branding_cache_expires_after_five_minutes() = runTest {
        var requests = 0
        var nowEpochMs = 1_000L
        val api = FaceCheckApi(
            config = config(),
            engine = MockEngine {
                requests++
                respondJson(BRANDING_BODY)
            },
            random = Random(0),
            sleep = {},
            nowEpochMs = { nowEpochMs },
        )

        api.getBranding()
        nowEpochMs += 299_999L
        api.getBranding()
        assertEquals(1, requests)

        nowEpochMs += 1L
        api.getBranding()
        assertEquals(2, requests)
    }

    @Test
    fun liveness_session_creation_sends_location_profile_and_subject() = runTest {
        var request: HttpRequestData? = null
        var body = ""
        val api = api {
            request = it
            body = it.body.readAsText()
            respondJson(LIVENESS_SESSION_BODY)
        }

        val descriptor = api.createLivenessSession(
            operation = "enroll",
            subjectId = "person_demo_01",
            requestedModelProfileId = "arcface-w600k-mbf-r1",
            location = FRESH_LOCATION,
        )

        assertEquals(HttpMethod.Post, checkNotNull(request).method)
        assertEquals("$BASE_URL/livenessSessions", checkNotNull(request).url.toString())
        assertEquals(TEST_KEY, checkNotNull(request).headers["X-Api-Key"])
        assertContains(checkNotNull(request).body.contentType.toString(), "application/json")
        assertContains(body, "operation")
        assertContains(body, "person_demo_01")
        assertContains(body, "platform")
        assertContains(body, PlatformClientInfo.platform)
        assertContains(body, "requestedModelProfileId")
        assertContains(body, "arcface-w600k-mbf-r1")
        assertContains(body, "19.4326")
        assertEquals("ls_abcdefghijklmnopqrst", descriptor.sessionId)
        assertEquals(listOf("turn_left", "turn_right"), descriptor.challengePlan.map { it.wire })
        assertEquals(3, descriptor.capturePolicy.visibleSteps)
    }

    @Test
    fun a_liveness_session_rejection_logs_only_the_structured_failure_envelope() = runTest {
        val previousLevel = FaceCheckLogger.level
        val previousSink = FaceCheckLogger.sink
        val warningLines = mutableListOf<String>()
        FaceCheckLogger.level = FaceCheckLogLevel.WARN
        FaceCheckLogger.sink = FaceCheckLogSink { _, message -> warningLines += message }

        try {
            val api = api {
                respondJson(
                    """{"error":{"code":"LOCATION_REQUIRED","message":"sensitive session diagnostic"}}""",
                    HttpStatusCode.BadRequest,
                )
            }

            assertFailsWith<FaceCheckException> {
                api.createLivenessSession(
                    operation = "enroll",
                    subjectId = "person_demo_01",
                    requestedModelProfileId = "arcface-w600k-mbf-r1",
                    location = FRESH_LOCATION,
                )
            }

            assertEquals(
                listOf("operation=liveness_session code=LOCATION_REQUIRED httpStatus=400 retryable=false"),
                warningLines,
            )
            assertFalse(warningLines.joinToString().contains("sensitive session diagnostic"))
        } finally {
            FaceCheckLogger.level = previousLevel
            FaceCheckLogger.sink = previousSink
        }
    }

    @Test
    fun enroll_sends_session_profile_manifest_and_five_evidence_files() = runTest {
        var body = ""
        val api = api {
            body = it.body.readAsText()
            respondJson("""{"enrolled":true,"subjectId":"test_9f86d081"}""")
        }

        api.enroll(
            session = livenessDescriptor(),
            evidence = evidenceBundle(),
            grant = null,
            overwrite = false,
            ine = null,
        )

        assertContains(body, "livenessSessionId")
        assertContains(body, "ls_abcdefghijklmnopqrst")
        assertContains(body, "modelProfileId")
        assertContains(body, "arcface-w600k-mbf-r1")
        listOf("front_initial", "turn_first", "center_between", "turn_second", "front_final")
            .forEachIndexed { index, role ->
                assertContains(body, "name=\"evidence_$index\"")
                assertContains(body, "filename=\"evidence_$index.jpg.json\"")
                assertContains(body, role)
        }
        assertFalse(body.contains("filename=\"selfie.jpg.json\""), "legacy selfie part: $body")
    }

    @Test
    fun attach_identity_document_sends_the_front_and_back_parts_separately() = runTest {
        var body = ""
        val api = api {
            body = it.body.readAsText()
            respondJson(
                """
                {
                  "enrolled":true,
                  "subjectId":"test_9f86d081",
                  "ineEnrolled":true,
                  "ineSavedAt":"2026-08-23T17:58:00Z",
                  "documentStatus":"complete",
                  "identityDocument":{
                    "version":1,
                    "status":"complete",
                    "model":"H",
                    "modelConfidence":0.94,
                    "faceSimilarity":0.91,
                    "ocr":{
                      "curp":{"value":"GOCB900101HJCLRL09","confidence":0.97,"side":"front","valid":true},
                      "cic":{"value":"012345678","confidence":0.95,"side":"back","valid":true},
                      "claveElector":null,"nombre":null,"fechaNacimiento":null,"sexo":null,
                      "domicilio":null,"seccion":null,"vigencia":null
                    },
                    "signatureAvailable":true,
                    "warnings":[],
                    "validatedAt":"2026-08-23T17:58:00Z"
                  },
                  "mode":"test"
                }
                """.trimIndent(),
            )
        }

        val result = api.attachIdentityDocument(
            subjectId = "person_demo_01",
            document = IdentityDocument(front = INE_FRONT, back = INE_BACK),
            location = FRESH_LOCATION,
        )

        assertTrue(result.ineEnrolled)
        assertEquals("2026-08-23T17:58:00Z", result.ineSavedAt)
        assertEquals(IneModel.H, result.identityDocument?.model)
        assertEquals("012345678", result.identityDocument?.ocr?.cic?.value)
        assertTrue(result.identityDocument?.signatureAvailable == true)
        assertContains(body, "subjectId")
        assertContains(body, "person_demo_01")
        assertContains(body, "locationContext")
        assertContains(body, "name=\"ineFront\"")
        assertContains(body, "name=\"ineBack\"")
        assertContains(body, INE_FRONT.decodeToString())
        assertContains(body, INE_BACK.decodeToString())
        assertFalse(body.contains("name=\"ine\""), "legacy single-file INE part: $body")
    }

    @Test
    fun validate_ine_front_returns_similarity_before_the_back_capture() = runTest {
        var body = ""
        val api = api {
            body = it.body.readAsText()
            respondJson(
                """
                {
                  "subjectId":"person_demo_01",
                  "matched":true,
                  "matchScore":0.91,
                  "similarityPercent":91.0,
                  "validatedBy":"server",
                  "validatedAt":"2026-08-23T12:00:00+00:00",
                  "modelProfileId":"arcface-w600k-mbf-r1",
                  "embeddingSchemaId":"arcface-w600k-mbf-r1:512"
                }
                """.trimIndent(),
            )
        }

        val result = api.validateIneFront("person_demo_01", INE_FRONT)

        assertTrue(result.matched)
        assertEquals(91.0, result.similarityPercent)
        assertContains(body, "subjectId")
        assertContains(body, "person_demo_01")
        assertContains(body, "name=\"ineFront\"")
        assertContains(body, INE_FRONT.decodeToString())
    }

    // --- Errors ---------------------------------------------------------------

    @Test
    fun the_error_envelope_becomes_a_typed_exception() = runTest {
        val api = api {
            respondJson(
                """{"error":{"code":"NOT_ENROLLED","message":"Este correo no tiene un registro facial.","details":{"mode":"test"}}}""",
                HttpStatusCode.NotFound,
            )
        }

        val failure = assertFailsWith<FaceCheckException> {
            api.verify("person_demo_unknown", SELFIE)
        }

        assertEquals(FaceCheckErrorCode.NOT_ENROLLED, failure.code)
        assertEquals(404, failure.httpStatus)
        assertEquals("Este correo no tiene un registro facial.", failure.message)
        assertEquals("test", failure.details["mode"])
        assertFalse(failure.isRetryable)
    }

    @Test
    fun a_rate_limit_exposes_its_retry_hint() = runTest {
        val api = api {
            respondJson(
                """{"error":{"code":"RATE_LIMITED","message":"Demasiados intentos.","details":{"retryAfterSeconds":42,"lockedUntil":"2026-08-10T18:30:00Z"}}}""",
                HttpStatusCode.TooManyRequests,
            )
        }

        val failure = assertFailsWith<FaceCheckException> {
            api.verify("person_demo_01", SELFIE)
        }

        assertEquals(FaceCheckErrorCode.RATE_LIMITED, failure.code)
        assertEquals(42, failure.retryAfterSeconds)
        assertEquals("2026-08-10T18:30:00Z", failure.lockedUntil?.toString())
    }

    @Test
    fun an_unrecognised_code_degrades_instead_of_crashing() = runTest {
        val api = api {
            respondJson(
                """{"error":{"code":"SOMETHING_ADDED_LATER","message":"Algo pasó."}}""",
                HttpStatusCode.BadRequest,
            )
        }

        val failure = assertFailsWith<FaceCheckException> {
            api.enroll("person_demo_01", SELFIE)
        }

        assertEquals(FaceCheckErrorCode.UNKNOWN, failure.code)
        assertEquals("Algo pasó.", failure.message)
    }

    @Test
    fun an_unparseable_success_body_is_reported_as_an_invalid_response() = runTest {
        val api = api { respondJson("not json at all") }

        val failure = assertFailsWith<FaceCheckException> {
            api.enroll("person_demo_01", SELFIE)
        }
        assertEquals(FaceCheckErrorCode.INVALID_RESPONSE, failure.code)
    }

    // --- Retries --------------------------------------------------------------

    @Test
    fun a_4xx_is_never_retried() = runTest {
        // /verify bills the tenant and counts against the subject's lockout streak
        // on every attempt: retrying a 403 would spend three of a user's five
        // allowed failures on one tap and lock them out of their own account.
        var attempts = 0
        val api = api {
            attempts++
            respondJson(
                """{"error":{"code":"REENROLLMENT_FACE_MISMATCH","message":"No coincide."}}""",
                HttpStatusCode.Forbidden,
            )
        }

        assertFailsWith<FaceCheckException> {
            api.enroll("person_demo_01", SELFIE, overwrite = true)
        }
        assertEquals(1, attempts)
    }

    @Test
    fun a_5xx_is_retried_up_to_the_configured_limit_and_then_succeeds() = runTest {
        var attempts = 0
        val api = api {
            attempts++
            if (attempts <= 2) {
                respondJson("""{"error":{"code":"INTERNAL","message":"boom"}}""", HttpStatusCode.InternalServerError)
            } else {
                respondJson(ENROLL_BODY)
            }
        }

        assertTrue(api.enroll("person_demo_01", SELFIE).enrolled)
        assertEquals(3, attempts)
    }

    @Test
    fun a_5xx_that_never_clears_surfaces_the_backend_error() = runTest {
        var attempts = 0
        val api = api {
            attempts++
            respondJson(
                """{"error":{"code":"KEY_SERVICE_UNAVAILABLE","message":"No disponible."}}""",
                HttpStatusCode.ServiceUnavailable,
            )
        }

        val failure = assertFailsWith<FaceCheckException> {
            api.enroll("person_demo_01", SELFIE)
        }

        assertEquals(FaceCheckErrorCode.KEY_SERVICE_UNAVAILABLE, failure.code)
        assertTrue(failure.isRetryable)
        assertEquals(3, attempts, "expected the original attempt plus two retries")
    }

    @Test
    fun a_retriable_failure_logs_only_the_structured_failure_envelope() = runTest {
        val previousLevel = FaceCheckLogger.level
        val previousSink = FaceCheckLogger.sink
        val warningLines = mutableListOf<String>()
        FaceCheckLogger.level = FaceCheckLogLevel.WARN
        FaceCheckLogger.sink = FaceCheckLogSink { _, message -> warningLines += message }

        try {
            var attempts = 0
            val api = api(maxRetries = 1) {
                attempts++
                respondJson(
                    """{"error":{"code":"INTERNAL","message":"sensitive diagnostic payload"}}""",
                    HttpStatusCode.InternalServerError,
                )
            }

            assertFailsWith<FaceCheckException> { api.enroll("person_demo_01", SELFIE) }

            assertEquals(2, attempts)
            assertEquals(
                listOf(
                    "operation=enroll code=INTERNAL httpStatus=500 retryable=true",
                    "operation=enroll code=INTERNAL httpStatus=500 retryable=true",
                ),
                warningLines,
            )
            assertFalse(warningLines.joinToString().contains("sensitive diagnostic payload"))
        } finally {
            FaceCheckLogger.level = previousLevel
            FaceCheckLogger.sink = previousSink
        }
    }

    @Test
    fun a_transport_failure_is_retried_and_then_reported_as_a_network_error() = runTest {
        var attempts = 0
        val api = api(maxRetries = 1) {
            attempts++
            throw kotlinx.io.IOException("connection reset")
        }

        val failure = assertFailsWith<FaceCheckException> {
            api.verify("person_demo_01", SELFIE)
        }

        assertEquals(FaceCheckErrorCode.NETWORK_ERROR, failure.code)
        assertEquals(2, attempts)
    }

    @Test
    fun retries_can_be_switched_off_entirely() = runTest {
        var attempts = 0
        val api = api(maxRetries = 0) {
            attempts++
            respondJson("""{"error":{"code":"INTERNAL","message":"boom"}}""", HttpStatusCode.InternalServerError)
        }

        assertFailsWith<FaceCheckException> { api.enroll("person_demo_01", SELFIE) }
        assertEquals(1, attempts)
    }

    @Test
    fun enroll_recovers_after_503_followed_by_409_liveness_processing_until_server_completes() = runTest {
        var enrollAttempts = 0
        val api = api(maxRetries = 2) {
            enrollAttempts++
            when (enrollAttempts) {
                1 -> respondJson(
                    """{"error":{"code":"INTERNAL","message":"gateway timeout"}}""",
                    HttpStatusCode.ServiceUnavailable,
                )
                2, 3 -> respondJson(
                    """{"error":{"code":"LIVENESS_PROCESSING","message":"La sesión de liveness todavía se está procesando."}}""",
                    HttpStatusCode.Conflict,
                )
                else -> respondJson(ENROLL_BODY)
            }
        }

        val result = api.enroll("person_demo_01", SELFIE)

        assertTrue(result.enrolled)
        assertEquals(4, enrollAttempts)
    }

    @Test
    fun liveness_processing_stops_after_bounded_polling_and_surfaces_error() = runTest {
        var enrollAttempts = 0
        val api = api(maxRetries = 2) {
            enrollAttempts++
            respondJson(
                """{"error":{"code":"LIVENESS_PROCESSING","message":"La sesión de liveness todavía se está procesando."}}""",
                HttpStatusCode.Conflict,
            )
        }

        val error = assertFailsWith<FaceCheckException> {
            api.enroll("person_demo_01", SELFIE)
        }

        assertEquals(FaceCheckErrorCode.LIVENESS_PROCESSING, error.code)
        assertEquals(9, enrollAttempts)
    }

    @Test
    fun warmup_encryption_key_prefetches_and_caches_the_key() = runTest {
        var keyRequests = 0
        val api = FaceCheckApi(
            config = config(maxRetries = 1),
            engine = MockEngine { request ->
                if (request.url.encodedPath.endsWith("/encryptionKey")) {
                    keyRequests++
                    respondJson(
                        """{"keyId":"enc-test-1","algorithm":"RSA-OAEP-256","publicKeyPem":"-----BEGIN PUBLIC KEY-----\nTEST\n-----END PUBLIC KEY-----"}""",
                    )
                } else {
                    respondJson(ENROLL_BODY)
                }
            },
            sleep = {},
            encryptPayload = { plaintext, key ->
                EncryptedEnvelope(
                    version = 1,
                    keyId = key.keyId,
                    wrappedKey = "test-wrapped-key",
                    iv = "test-iv",
                    ciphertext = plaintext.decodeToString(),
                    tag = "test-tag",
                )
            },
        )

        api.warmupEncryptionKey()
        val result = api.enroll("person_demo_01", SELFIE)

        assertTrue(result.enrolled)
        assertEquals(1, keyRequests)
    }

    @Test
    fun branch_checkin_sends_device_id_header_and_surfaces_device_unlinked_error() = runTest {
        val seenDeviceHeaders = mutableListOf<String?>()
        var attempts = 0
        val api = FaceCheckApi(
            config = FaceCheckConfig(
                apiKey = "fc_branch_live_${"B".repeat(43)}",
                baseUrl = BASE_URL,
                maxRetries = 2,
            ),
            initialEncryptionKey = RequestEncryptionKey(
                keyId = "rk_branch_test",
                publicKeyPem = "unused-in-test",
            ),
            engine = MockEngine { request ->
                seenDeviceHeaders += request.headers["X-FaceCheck-Device-Id"]
                attempts++
                if (attempts == 1) {
                    respondJson(
                        """
                        {
                          "verified": true,
                          "matched": true,
                          "operation": "checkin",
                          "verificationId": "ver_789",
                          "branchId": "br_norte",
                          "branchName": "Sucursal Norte",
                          "similarity": 0.95,
                          "similarityPercent": 95.0,
                          "units": 1,
                          "completedAt": "2026-12-05T19:00:00Z",
                          "deviceId": "dev_reader_01",
                          "deviceAlias": "Puerta Principal",
                          "subjectDisplayName": "Carlos Ruiz",
                          "subjectPhotoUrl": "https://storage.googleapis.com/facecheck-mx/carlos.jpg"
                        }
                        """.trimIndent(),
                    )
                } else {
                    respondJson(
                        """
                        {
                          "error": {
                            "code": "DEVICE_UNLINKED",
                            "message": "Este checador fue sacado de sesión por el administrador."
                          }
                        }
                        """.trimIndent(),
                        status = HttpStatusCode.Forbidden,
                    )
                }
            },
            sleep = {},
            encryptPayload = { plaintext, key ->
                EncryptedEnvelope(
                    version = 1,
                    keyId = key.keyId,
                    wrappedKey = "test-wrapped-key",
                    iv = "test-iv",
                    ciphertext = plaintext.decodeToString(),
                    tag = "test-tag",
                )
            },
        )

        val checkInResult = api.checkIn(SELFIE, location = null, deviceId = " dev_reader_01 ")
        assertEquals("Carlos Ruiz", checkInResult.subjectDisplayName)
        assertEquals("https://storage.googleapis.com/facecheck-mx/carlos.jpg", checkInResult.subjectPhotoUrl)
        assertEquals("dev_reader_01", checkInResult.deviceId)
        assertEquals("Puerta Principal", checkInResult.deviceAlias)

        val ex = assertFailsWith<FaceCheckException> {
            api.checkIn(SELFIE, location = null, deviceId = "dev_reader_01")
        }
        assertEquals(FaceCheckErrorCode.DEVICE_UNLINKED, ex.code)
        assertEquals(403, ex.httpStatus)
        // 403 must not be retried, so total calls across the two checkIn invocations is 2.
        assertEquals(listOf<String?>("dev_reader_01", "dev_reader_01"), seenDeviceHeaders)
    }
}

private fun livenessDescriptor() = com.borealnetwork.facecheck.liveness.LivenessSessionDescriptor(
    sessionId = "ls_abcdefghijklmnopqrst",
    subjectId = "person_demo_01",
    operation = "enroll",
    expiresAt = Instant.parse("2026-08-14T12:02:00Z"),
    modelProfile = com.borealnetwork.facecheck.model.SessionModelProfile(
        id = "arcface-w600k-mbf-r1",
        displayName = "ArcFace Mobile · Recomendado",
        rank = 1,
    ),
    protocolVersion = "active-liveness-v1",
    challengePlan = listOf(
        com.borealnetwork.facecheck.liveness.ServerChallenge.TURN_LEFT,
        com.borealnetwork.facecheck.liveness.ServerChallenge.TURN_RIGHT,
    ),
    capturePolicy = com.borealnetwork.facecheck.liveness.CapturePolicy(
        visibleSteps = 3,
        maxEvidenceImages = 5,
        sessionTimeoutSeconds = 120,
    ),
)

private fun evidenceBundle() = com.borealnetwork.facecheck.liveness.CapturedEvidenceBundle(
    images = listOf(
        com.borealnetwork.facecheck.liveness.CapturedEvidence(
            com.borealnetwork.facecheck.liveness.EvidenceRole.FRONT_INITIAL,
            FRONT_INITIAL,
        ),
        com.borealnetwork.facecheck.liveness.CapturedEvidence(
            com.borealnetwork.facecheck.liveness.EvidenceRole.TURN_FIRST,
            TURN_FIRST,
        ),
        com.borealnetwork.facecheck.liveness.CapturedEvidence(
            com.borealnetwork.facecheck.liveness.EvidenceRole.CENTER_BETWEEN,
            CENTER_BETWEEN,
        ),
        com.borealnetwork.facecheck.liveness.CapturedEvidence(
            com.borealnetwork.facecheck.liveness.EvidenceRole.TURN_SECOND,
            TURN_SECOND,
        ),
        com.borealnetwork.facecheck.liveness.CapturedEvidence(
            com.borealnetwork.facecheck.liveness.EvidenceRole.FRONT_FINAL,
            FRONT_FINAL,
        ),
    ),
)

private fun MockRequestHandleScope.respondJson(
    body: String,
    status: HttpStatusCode = HttpStatusCode.OK,
) = respond(
    content = body,
    status = status,
    headers = headersOf(HttpHeaders.ContentType, "application/json"),
)

/**
 * Read an outgoing multipart body back out, so a test can assert on what
 * actually went on the wire rather than on what the builder was handed.
 */
private suspend fun OutgoingContent.readAsText(): String = when (this) {
    is OutgoingContent.ByteArrayContent -> bytes().decodeToString()
    is OutgoingContent.WriteChannelContent -> coroutineScope {
        val channel = ByteChannel(autoFlush = true)
        launch {
            try {
                writeTo(channel)
            } finally {
                channel.flushAndClose()
            }
        }
        channel.readRemaining().readByteArray().decodeToString()
    }
    else -> ""
}
