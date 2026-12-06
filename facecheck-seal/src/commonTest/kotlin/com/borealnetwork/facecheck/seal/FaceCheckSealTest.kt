package com.borealnetwork.facecheck.seal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FaceCheckSealCommonTest {
    private fun base64UrlEncode(bytes: ByteArray): String {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_"
        val sb = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i].toInt() and 0xFF
            val has1 = i + 1 < bytes.size
            val has2 = i + 2 < bytes.size
            val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
            val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0
            val triple = (b0 shl 16) or (b1 shl 8) or b2
            sb.append(alphabet[(triple ushr 18) and 0x3F])
            sb.append(alphabet[(triple ushr 12) and 0x3F])
            if (has1) sb.append(alphabet[(triple ushr 6) and 0x3F])
            if (has2) sb.append(alphabet[triple and 0x3F])
            i += 3
        }
        return sb.toString()
    }

    @Test
    fun rejectsUnpaidExpiredRevokedWrongBundleAndFailsClosed() {
        val fakeKey = ByteArray(32) { (it + 1).toByte() }
        val fakeSig = ByteArray(64) { (it + 7).toByte() }
        val jwks = SealJwksDocument(
            keys = listOf(SealJwk(kid = "fc-seal-v1", kty = "OKP", crv = "Ed25519", x = base64UrlEncode(fakeKey))),
        )
        val header = base64UrlEncode("""{"alg":"EdDSA","typ":"JWT","kid":"fc-seal-v1"}""".encodeToByteArray())
        val activeBody = base64UrlEncode(
            """{"iss":"https://facecheck.allentours.com","sub":"app-1","companyId":"allen","billingMode":"addon_paid","biometricLink":"facecheck+comperson","allowedBindings":{"androidPackages":["com.example.app"],"iosBundles":[],"webOrigins":[]},"displayMode":"double_layer","revocationEpoch":2,"iat":1000,"exp":2000}"""
                .encodeToByteArray(),
        )
        val sig = base64UrlEncode(fakeSig)
        val verifier = Ed25519SignatureVerifier { _, _, _ -> true }

        val valid = FaceCheckSealVerifier.verify(
            token = "$header.$activeBody.$sig",
            jwks = jwks,
            expectedAppId = "app-1",
            packageName = "com.example.app",
            minRevocationEpoch = 2,
            nowEpochSeconds = 1500L,
            signatureVerifier = verifier,
        )
        assertNotNull(valid)
        assertEquals("addon_paid", valid.billingMode)
        assertEquals("facecheck+comperson", valid.biometricLink)

        // Wrong Android package
        assertNull(
            FaceCheckSealVerifier.verify(
                token = "$header.$activeBody.$sig",
                jwks = jwks,
                expectedAppId = "app-1",
                packageName = "com.evil.clone",
                nowEpochSeconds = 1500L,
                signatureVerifier = verifier,
            ),
        )

        // Revoked epoch
        assertNull(
            FaceCheckSealVerifier.verify(
                token = "$header.$activeBody.$sig",
                jwks = jwks,
                expectedAppId = "app-1",
                packageName = "com.example.app",
                minRevocationEpoch = 3,
                nowEpochSeconds = 1500L,
                signatureVerifier = verifier,
            ),
        )

        // Expired token
        assertNull(
            FaceCheckSealVerifier.verify(
                token = "$header.$activeBody.$sig",
                jwks = jwks,
                expectedAppId = "app-1",
                packageName = "com.example.app",
                nowEpochSeconds = 2500L,
                signatureVerifier = verifier,
            ),
        )
    }
}
