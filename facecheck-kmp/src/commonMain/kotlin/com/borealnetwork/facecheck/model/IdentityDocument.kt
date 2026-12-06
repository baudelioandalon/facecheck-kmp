package com.borealnetwork.facecheck.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * The two sides of the identity document that the backend receives.
 *
 * The front is the one that carries the face used for comparison plus the
 * visible textual fields extracted by OCR. The back is retained as evidence and
 * for future document-validation work.
 */
@Serializable
data class IdentityDocument(
    val front: ByteArray,
    val back: ByteArray,
)

/** Current and historical INE layouts accepted by the server-side document pipeline. */
@Serializable
enum class IneModel {
    E,
    F,
    G,
    H,
    I,
    J,
    @SerialName("unknown")
    UNKNOWN,
}

@Serializable
enum class IdentityDocumentSide {
    @SerialName("front")
    FRONT,
    @SerialName("back")
    BACK,
}

@Serializable
enum class IdentityDocumentResultStatus {
    @SerialName("complete")
    COMPLETE,
}

@Serializable
enum class IdentityDocumentWarning {
    @SerialName("INE_MODEL_UNCERTAIN")
    MODEL_UNCERTAIN,
    @SerialName("INE_OCR_PARTIAL")
    OCR_PARTIAL,
    @SerialName("INE_SIGNATURE_NOT_FOUND")
    SIGNATURE_NOT_FOUND,
}

/** One OCR value accepted by the backend after format and confidence validation. */
@Serializable
data class IdentityDocumentField(
    val value: String,
    val confidence: Double,
    val side: IdentityDocumentSide,
    val valid: Boolean,
)

/** Stable OCR surface. Missing or low-confidence values remain null. */
@Serializable
data class IdentityDocumentOcr(
    val curp: IdentityDocumentField? = null,
    val cic: IdentityDocumentField? = null,
    val claveElector: IdentityDocumentField? = null,
    val nombre: IdentityDocumentField? = null,
    val fechaNacimiento: IdentityDocumentField? = null,
    val sexo: IdentityDocumentField? = null,
    val domicilio: IdentityDocumentField? = null,
    val seccion: IdentityDocumentField? = null,
    val vigencia: IdentityDocumentField? = null,
)

/**
 * Safe server result for a validated INE.
 *
 * It contains typed OCR and evidence availability, never image bytes, object paths,
 * signed URLs, embeddings or a claim that the cropped signature is authentic.
 */
@Serializable
data class IdentityDocumentResult(
    val version: Int,
    val status: IdentityDocumentResultStatus,
    val model: IneModel,
    val modelConfidence: Double? = null,
    val faceSimilarity: Double,
    val ocr: IdentityDocumentOcr,
    val signatureAvailable: Boolean,
    val warnings: List<IdentityDocumentWarning> = emptyList(),
    val validatedAt: String,
)
