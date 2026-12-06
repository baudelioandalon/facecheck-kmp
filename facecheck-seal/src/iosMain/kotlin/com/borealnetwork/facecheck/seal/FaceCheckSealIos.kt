package com.borealnetwork.facecheck.seal

import kotlin.concurrent.AtomicReference

private val iosEd25519Hook = AtomicReference<Ed25519SignatureVerifier?>(null)

/**
 * Registers the native Apple CryptoKit Ed25519 verifier exported by the Swift `FaceCheckSeal`
 * companion module so shared KMP seal verification succeeds identically on iOS.
 */
fun registerIosEd25519Verifier(verifier: Ed25519SignatureVerifier) {
    iosEd25519Hook.value = verifier
}

internal actual fun platformEd25519Verify(
    signingInput: ByteArray,
    signature: ByteArray,
    publicKey: ByteArray,
): Boolean {
    val hook = iosEd25519Hook.value ?: return false
    return runCatching {
        hook.verify(signingInput, signature, publicKey)
    }.getOrDefault(false)
}
