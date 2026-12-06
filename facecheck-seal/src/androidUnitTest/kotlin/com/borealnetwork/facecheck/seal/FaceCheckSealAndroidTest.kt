package com.borealnetwork.facecheck.seal

import java.security.KeyPairGenerator
import java.security.Signature
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FaceCheckSealAndroidEd25519Test {
    @Test
    fun verifiesRealJcaEd25519SealAndRejectsTamperedToken() {
        val generator = KeyPairGenerator.getInstance("Ed25519")
        val pair = generator.generateKeyPair()
        val spki = pair.public.encoded
        val rawPublicKey = spki.copyOfRange(spki.size - 32, spki.size)

        val encoder = Base64.getUrlEncoder().withoutPadding()
        val jwks = SealJwksDocument(
            keys = listOf(
                SealJwk(
                    kid = "fc-seal-v1",
                    kty = "OKP",
                    crv = "Ed25519",
                    x = encoder.encodeToString(rawPublicKey),
                ),
            ),
        )

        val header = encoder.encodeToString("""{"alg":"EdDSA","typ":"JWT","kid":"fc-seal-v1"}""".toByteArray())
        val payload = encoder.encodeToString(
            """{"iss":"https://facecheck.allentours.com","sub":"clusterme","companyId":"allen","billingMode":"allen_internal_exempt","biometricLink":"facecheck+comperson","allowedBindings":{"androidPackages":["com.borealnetwork.clusterme"],"iosBundles":["com.borealnetwork.ClusterMe"],"webOrigins":["https://clusterme.app"]},"displayMode":"double_layer","revocationEpoch":1,"iat":1700000000,"exp":1700086400}"""
                .toByteArray(),
        )
        val signingInput = "$header.$payload"
        val signer = Signature.getInstance("Ed25519")
        signer.initSign(pair.private)
        signer.update(signingInput.toByteArray())
        val sig = encoder.encodeToString(signer.sign())
        val token = "$signingInput.$sig"

        val verified = FaceCheckSealVerifier.verify(
            token = token,
            jwks = jwks,
            expectedAppId = "clusterme",
            packageName = "com.borealnetwork.clusterme",
            nowEpochSeconds = 1700001000L,
        )
        assertNotNull(verified)
        assertEquals("allen_internal_exempt", verified.billingMode)
        assertEquals("facecheck+comperson", verified.biometricLink)

        // Tampered signature must fail closed
        val tamperedSig = sig.dropLast(2) + if (sig.endsWith("AA")) "BB" else "AA"
        assertNull(
            FaceCheckSealVerifier.verify(
                token = "$signingInput.$tamperedSig",
                jwks = jwks,
                expectedAppId = "clusterme",
                packageName = "com.borealnetwork.clusterme",
                nowEpochSeconds = 1700001000L,
            ),
        )
    }
}
