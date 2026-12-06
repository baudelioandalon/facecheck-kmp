package com.borealnetwork.facecheck.seal

import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

// RFC 8410 ASN.1 SubjectPublicKeyInfo header for raw 32-byte Ed25519 public key.
private val ED25519_SPKI_PREFIX = byteArrayOf(
    0x30, 0x2A, 0x30, 0x05, 0x06, 0x03, 0x2B, 0x65, 0x70, 0x03, 0x21, 0x00,
)

internal actual fun platformEd25519Verify(
    signingInput: ByteArray,
    signature: ByteArray,
    publicKey: ByteArray,
): Boolean {
    if (publicKey.size != 32 || signature.size != 64) return false
    return runCatching {
        val spkiBytes = ED25519_SPKI_PREFIX + publicKey
        val keyFactory = KeyFactory.getInstance("Ed25519")
        val key = keyFactory.generatePublic(X509EncodedKeySpec(spkiBytes))
        val verifier = Signature.getInstance("Ed25519")
        verifier.initVerify(key)
        verifier.update(signingInput)
        verifier.verify(signature)
    }.getOrDefault(false)
}
