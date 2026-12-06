package com.borealnetwork.facecheck.camera

import kotlin.math.max
import kotlin.math.min

/** Plain upright-space candidate box extracted from ML Kit for pure filtering and unit tests. */
internal data class DetectedFaceBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val trackingId: Int? = null,
)

/** Filtered decision emitted per camera frame before ChallengeMachine scores it. */
internal data class FilteredFaceSelection(
    val primaryIndex: Int,
    val effectiveFaceCount: Int,
    val rawValidFaceCount: Int,
)

/**
 * Filters noisy ML Kit detections (overlapping duplicates, out-of-frame boxes, tiny background
 * clutter) and requires sustained consecutive multi-face presence before signaling MULTIPLE_FACES.
 */
internal class FaceDetectionFilter(
    private val minFaceWidthRatio: Float = MIN_FACE_WIDTH_RATIO,
    private val minVisibleFraction: Float = MIN_VISIBLE_AREA_FRACTION,
    private val nmsIouThreshold: Float = NMS_IOU_THRESHOLD,
    private val nmsContainmentThreshold: Float = NMS_CONTAINMENT_THRESHOLD,
    private val minSecondaryWidthRatio: Float = MIN_SECONDARY_WIDTH_RATIO,
    private val confirmMultiFaceFrames: Int = CONFIRM_MULTI_FACE_FRAMES,
    private val confirmMultiFaceDurationMs: Long = CONFIRM_MULTI_FACE_DURATION_MS,
) {
    private var lastPrimaryTrackingId: Int? = null
    private var multiFaceStreakFrames: Int = 0
    private var multiFaceStreakStartMs: Long? = null

    fun reset() {
        lastPrimaryTrackingId = null
        multiFaceStreakFrames = 0
        multiFaceStreakStartMs = null
    }

    fun evaluate(
        candidates: List<DetectedFaceBox>,
        uprightWidth: Int,
        uprightHeight: Int,
        timestampMs: Long,
    ): FilteredFaceSelection? {
        if (candidates.isEmpty() || uprightWidth <= 0 || uprightHeight <= 0) {
            clearMultiFaceStreak()
            return null
        }

        val accepted = filterValidCandidates(candidates, uprightWidth, uprightHeight)
        if (accepted.isEmpty()) {
            clearMultiFaceStreak()
            return null
        }

        val largest = accepted.first()
        val tracked = lastPrimaryTrackingId?.let { targetId ->
            accepted.firstOrNull { item ->
                item.box.trackingId == targetId &&
                    item.clippedWidth >= largest.clippedWidth * TRACKED_PRIMARY_MIN_RATIO
            }
        }
        val primary = tracked ?: largest
        primary.box.trackingId?.let { lastPrimaryTrackingId = it }

        if (accepted.size <= 1) {
            clearMultiFaceStreak()
            return FilteredFaceSelection(
                primaryIndex = primary.originalIndex,
                effectiveFaceCount = 1,
                rawValidFaceCount = 1,
            )
        }

        val startMs = multiFaceStreakStartMs ?: timestampMs.also { multiFaceStreakStartMs = it }
        multiFaceStreakFrames += 1
        val sustainedMs = (timestampMs - startMs).coerceAtLeast(0L)
        val confirmedMultiFace =
            multiFaceStreakFrames >= confirmMultiFaceFrames && sustainedMs >= confirmMultiFaceDurationMs

        return FilteredFaceSelection(
            primaryIndex = primary.originalIndex,
            effectiveFaceCount = if (confirmedMultiFace) accepted.size else 1,
            rawValidFaceCount = accepted.size,
        )
    }

    internal fun filterValidCandidates(
        candidates: List<DetectedFaceBox>,
        uprightWidth: Int,
        uprightHeight: Int,
    ): List<ClippedCandidate> {
        val clipped = candidates.mapIndexedNotNull { index, box ->
            val rawW = box.right - box.left
            val rawH = box.bottom - box.top
            if (rawW <= 0 || rawH <= 0) return@mapIndexedNotNull null

            val cLeft = box.left.coerceIn(0, uprightWidth)
            val cTop = box.top.coerceIn(0, uprightHeight)
            val cRight = box.right.coerceIn(0, uprightWidth)
            val cBottom = box.bottom.coerceIn(0, uprightHeight)
            val cW = cRight - cLeft
            val cH = cBottom - cTop
            if (cW <= 0 || cH <= 0) return@mapIndexedNotNull null

            val visibleFraction = (cW.toLong() * cH.toLong()).toFloat() / (rawW.toLong() * rawH.toLong()).toFloat()
            if (visibleFraction < minVisibleFraction) return@mapIndexedNotNull null

            val widthRatio = cW.toFloat() / uprightWidth.toFloat()
            if (widthRatio < minFaceWidthRatio) return@mapIndexedNotNull null

            ClippedCandidate(
                originalIndex = index,
                box = box,
                left = cLeft,
                top = cTop,
                right = cRight,
                bottom = cBottom,
            )
        }.sortedByDescending { it.area }

        if (clipped.isEmpty()) return emptyList()

        val deduplicated = mutableListOf<ClippedCandidate>()
        for (candidate in clipped) {
            val overlapsExisting = deduplicated.any { kept ->
                overlapMetricsExceedThreshold(kept, candidate)
            }
            if (!overlapsExisting) {
                deduplicated += candidate
            }
        }

        val primary = deduplicated.first()
        val minSecondaryWidth = primary.clippedWidth * minSecondaryWidthRatio
        return deduplicated.filterIndexed { idx, candidate ->
            idx == 0 || candidate.clippedWidth >= minSecondaryWidth
        }
    }

    private fun overlapMetricsExceedThreshold(a: ClippedCandidate, b: ClippedCandidate): Boolean {
        val interLeft = max(a.left, b.left)
        val interTop = max(a.top, b.top)
        val interRight = min(a.right, b.right)
        val interBottom = min(a.bottom, b.bottom)
        val interW = (interRight - interLeft).coerceAtLeast(0)
        val interH = (interBottom - interTop).coerceAtLeast(0)
        val interArea = interW.toLong() * interH.toLong()
        if (interArea <= 0L) return false

        val minArea = min(a.area, b.area).coerceAtLeast(1L)
        val containment = interArea.toFloat() / minArea.toFloat()
        if (containment >= nmsContainmentThreshold) return true

        val unionArea = (a.area + b.area - interArea).coerceAtLeast(1L)
        val iou = interArea.toFloat() / unionArea.toFloat()
        return iou >= nmsIouThreshold
    }

    private fun clearMultiFaceStreak() {
        multiFaceStreakFrames = 0
        multiFaceStreakStartMs = null
    }

    internal data class ClippedCandidate(
        val originalIndex: Int,
        val box: DetectedFaceBox,
        val left: Int,
        val top: Int,
        val right: Int,
        val bottom: Int,
    ) {
        val clippedWidth: Int get() = right - left
        val clippedHeight: Int get() = bottom - top
        val area: Long get() = clippedWidth.toLong() * clippedHeight.toLong()
    }

    private companion object {
        const val MIN_VISIBLE_AREA_FRACTION = 0.50f
        const val NMS_IOU_THRESHOLD = 0.20f
        const val NMS_CONTAINMENT_THRESHOLD = 0.40f
        const val MIN_SECONDARY_WIDTH_RATIO = 0.45f
        const val TRACKED_PRIMARY_MIN_RATIO = 0.65f
        const val CONFIRM_MULTI_FACE_FRAMES = 5
        const val CONFIRM_MULTI_FACE_DURATION_MS = 450L
    }
}
