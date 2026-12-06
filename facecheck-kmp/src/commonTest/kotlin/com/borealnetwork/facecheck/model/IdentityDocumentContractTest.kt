package com.borealnetwork.facecheck.model

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class IdentityDocumentContractTest {

    private val json = Json { encodeDefaults = true }

    @Test
    fun document_capture_policy_uses_stable_wire_values() {
        assertEquals(
            "\"FACE_ONLY\"",
            json.encodeToString(
                DocumentCapturePolicy.serializer(),
                DocumentCapturePolicy.FACE_ONLY,
            ),
        )
        assertEquals(
            "\"FACE_PLUS_INE\"",
            json.encodeToString(
                DocumentCapturePolicy.serializer(),
                DocumentCapturePolicy.FACE_PLUS_INE,
            ),
        )
    }

    @Test
    fun identity_document_round_trips_the_two_sides_independently() {
        val original = IdentityDocument(
            front = "front-bytes".encodeToByteArray(),
            back = "back-bytes".encodeToByteArray(),
        )

        val encoded = json.encodeToString(IdentityDocument.serializer(), original)
        val decoded = json.decodeFromString(IdentityDocument.serializer(), encoded)

        assertContentEquals(original.front, decoded.front)
        assertContentEquals(original.back, decoded.back)
    }

    @Test
    fun identity_document_status_keeps_the_expected_progress_states() {
        assertEquals("NONE", IdentityDocumentStatus.NONE.name)
        assertEquals("LEGACY_FRONT_ONLY", IdentityDocumentStatus.LEGACY_FRONT_ONLY.name)
        assertEquals("COMPLETE", IdentityDocumentStatus.COMPLETE.name)
        assertEquals("PROCESSING_FAILED", IdentityDocumentStatus.PROCESSING_FAILED.name)
    }

    @Test
    fun validated_identity_document_decodes_ocr_model_and_signature_availability() {
        val result = json.decodeFromString(
            IdentityDocumentResult.serializer(),
            """{
              "version":1,
              "status":"complete",
              "model":"H",
              "modelConfidence":0.94,
              "faceSimilarity":0.91,
              "ocr":{
                "curp":{"value":"GOCB900101HJCLRL09","confidence":0.97,"side":"front","valid":true},
                "cic":{"value":"123456789","confidence":0.95,"side":"back","valid":true},
                "claveElector":null,
                "nombre":null,
                "fechaNacimiento":null,
                "sexo":null,
                "domicilio":null,
                "seccion":null,
                "vigencia":null
              },
              "signatureAvailable":true,
              "warnings":["INE_OCR_PARTIAL"],
              "validatedAt":"2026-09-04T19:02:00Z"
            }""".trimIndent(),
        )

        assertEquals(IneModel.H, result.model)
        assertEquals(IdentityDocumentSide.FRONT, assertNotNull(result.ocr.curp).side)
        assertEquals("123456789", assertNotNull(result.ocr.cic).value)
        assertTrue(result.signatureAvailable)
        assertEquals(listOf(IdentityDocumentWarning.OCR_PARTIAL), result.warnings)
    }

    @Test
    fun attach_response_exposes_the_validated_document_without_changing_legacy_fields() {
        val result = json.decodeFromString(
            EnrollResult.serializer(),
            """{
              "enrolled":true,
              "subjectId":"subject_ine",
              "mode":"test",
              "ineEnrolled":true,
              "documentStatus":"complete",
              "identityDocument":{
                "version":1,"status":"complete","model":"J","modelConfidence":0.92,
                "faceSimilarity":0.9,
                "ocr":{"curp":null,"cic":null,"claveElector":null,"nombre":null,"fechaNacimiento":null,"sexo":null,"domicilio":null,"seccion":null,"vigencia":null},
                "signatureAvailable":false,"warnings":["INE_SIGNATURE_NOT_FOUND"],
                "validatedAt":"2026-09-04T19:02:00Z"
              }
            }""".trimIndent(),
        )

        assertTrue(result.ineEnrolled)
        assertEquals(IneModel.J, assertNotNull(result.identityDocument).model)
    }
}
