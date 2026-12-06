package com.borealnetwork.facecheck.model

import com.borealnetwork.facecheck.FaceCheckConfig
import com.borealnetwork.facecheck.FaceCheckLogger
import com.borealnetwork.facecheck.FaceCheckMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class BranchCheckInContractTest {

    @Test
    fun config_accepts_branch_tokens_and_redacts_them() {
        val token = "fc_branch_live_${"A".repeat(43)}"
        val config = FaceCheckConfig(
            apiKey = token,
            baseUrl = "https://us-central1-facecheck-mx.cloudfunctions.net",
        )
        assertTrue(config.isBranchToken)
        assertEquals(FaceCheckMode.LIVE, config.mode)

        val redacted = FaceCheckLogger.redact("header=$token")
        assertTrue(!redacted.contains(token))
        assertTrue(redacted.contains("fc_branch_live_***"))
    }

    @Test
    fun branch_checkin_result_decodes_matched_and_unmatched_payloads() {
        val json = Json { ignoreUnknownKeys = true }
        val matched = json.decodeFromString<BranchCheckInResult>(
            """
            {
              "verified": true,
              "matched": true,
              "operation": "checkin",
              "verificationId": "ver_123",
              "branchId": "br_centro",
              "branchName": "Sucursal Centro",
              "similarity": 0.94,
              "similarityPercent": 94.0,
              "units": 1,
              "completedAt": "2026-11-21T09:00:00Z"
            }
            """.trimIndent(),
        )
        assertTrue(matched.verified)
        assertTrue(matched.matched)
        assertEquals("Sucursal Centro", matched.branchName)
        assertEquals(1, matched.units)
        assertNull(matched.subjectDisplayName)
        assertNull(matched.subjectPhotoUrl)
        assertNull(matched.deviceId)
        assertNull(matched.deviceAlias)
    }

    @Test
    fun branch_checkin_result_decodes_subject_name_photo_url_and_device_metadata() {
        val json = Json { ignoreUnknownKeys = true }
        val result = json.decodeFromString<BranchCheckInResult>(
            """
            {
              "verified": true,
              "matched": true,
              "operation": "checkin",
              "verificationId": "ver_456",
              "branchId": "br_norte",
              "branchName": "Sucursal Norte",
              "similarity": 0.96,
              "similarityPercent": 96.0,
              "units": 1,
              "completedAt": "2026-12-05T18:30:00Z",
              "deviceId": "dev_kiosk_01",
              "deviceAlias": "Recepción Entrada",
              "subjectDisplayName": "Ana López",
              "subjectPhotoUrl": "https://storage.googleapis.com/facecheck-mx/ana.jpg?X-Goog-Signature=sig"
            }
            """.trimIndent(),
        )
        assertEquals("Ana López", result.subjectDisplayName)
        assertEquals(
            "https://storage.googleapis.com/facecheck-mx/ana.jpg?X-Goog-Signature=sig",
            result.subjectPhotoUrl,
        )
        assertEquals("dev_kiosk_01", result.deviceId)
        assertEquals("Recepción Entrada", result.deviceAlias)
    }

    @Test
    fun branch_bootstrap_decodes_optional_geofence_and_stays_backward_compatible() {
        val json = Json { ignoreUnknownKeys = true }
        val withGeofence = json.decodeFromString<BranchBootstrap>(
            """
            {
              "version": "1.0",
              "branchId": "br_centro",
              "branchName": "Sucursal Miramar",
              "appId": "app_123",
              "companyId": null,
              "mode": "test",
              "appName": "FaceCheck Checador",
              "branding": {
                "version": "1.0",
                "revision": 1,
                "appName": "FaceCheck Checador",
                "primaryColor": "#0066CC",
                "palette": {
                  "primary": "#0066CC",
                  "onPrimary": "#FFFFFF",
                  "background": "#0066CC",
                  "onBackground": "#FFFFFF",
                  "surface": "#1E293B",
                  "onSurface": "#FFFFFF",
                  "outline": "#334155"
                }
              },
              "geofence": {
                "latitude": 20.650955,
                "longitude": -105.196322,
                "radiusMeters": 30
              }
            }
            """.trimIndent(),
        )
        assertEquals(BranchGeofence(20.650955, -105.196322, 30), withGeofence.geofence)

        val withoutGeofence = json.decodeFromString<BranchBootstrap>(
            """
            {
              "version": "1.0",
              "branchId": "br_centro",
              "branchName": "Sucursal Miramar",
              "appId": "app_123",
              "mode": "test",
              "appName": "FaceCheck Checador",
              "branding": {
                "version": "1.0",
                "revision": 1,
                "appName": "FaceCheck Checador",
                "primaryColor": "#0066CC",
                "palette": {
                  "primary": "#0066CC",
                  "onPrimary": "#FFFFFF",
                  "background": "#0066CC",
                  "onBackground": "#FFFFFF",
                  "surface": "#1E293B",
                  "onSurface": "#FFFFFF",
                  "outline": "#334155"
                }
              }
            }
            """.trimIndent(),
        )
        assertNull(withoutGeofence.geofence)
    }
}
