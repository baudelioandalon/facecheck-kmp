package com.borealnetwork.facecheck.camera

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class FaceDetectionFilterTest {

    @Test
    fun `deduplicates overlapping ML Kit boxes on the same user into a single face`() {
        val filter = FaceDetectionFilter()
        val candidates = listOf(
            DetectedFaceBox(left = 100, top = 120, right = 360, bottom = 460, trackingId = 9),
            DetectedFaceBox(left = 115, top = 135, right = 345, bottom = 450, trackingId = 10),
            DetectedFaceBox(left = 140, top = 160, right = 310, bottom = 410, trackingId = 11),
        )

        val result = assertNotNull(filter.evaluate(candidates, uprightWidth = 480, uprightHeight = 640, timestampMs = 1_000L))
        assertEquals(0, result.primaryIndex)
        assertEquals(1, result.effectiveFaceCount)
        assertEquals(1, result.rawValidFaceCount)
    }

    @Test
    fun `drops out of frame boxes and sub threshold background clutter`() {
        val filter = FaceDetectionFilter()
        val candidates = listOf(
            DetectedFaceBox(left = -120, top = 100, right = -10, bottom = 240, trackingId = 1),
            DetectedFaceBox(left = 20, top = 40, right = 90, bottom = 120, trackingId = 2), // 14.5% < 20%
        )

        assertNull(filter.evaluate(candidates, uprightWidth = 480, uprightHeight = 640, timestampMs = 1_000L))
    }

    @Test
    fun `ignores tiny secondary reflection or background photo next to foreground subject`() {
        val filter = FaceDetectionFilter()
        val candidates = listOf(
            DetectedFaceBox(left = 100, top = 120, right = 420, bottom = 520, trackingId = 9), // 320px wide
            DetectedFaceBox(left = 0, top = 40, right = 100, bottom = 160, trackingId = 12), // 100px (< 45% of 320px)
        )

        val result = assertNotNull(filter.evaluate(candidates, uprightWidth = 480, uprightHeight = 640, timestampMs = 1_000L))
        assertEquals(1, result.effectiveFaceCount)
        assertEquals(1, result.rawValidFaceCount)
    }

    @Test
    fun `ignores single frame phantom second face and requires sustained confirmation`() {
        val filter = FaceDetectionFilter()
        val singleUser = listOf(
            DetectedFaceBox(left = 100, top = 120, right = 320, bottom = 400, trackingId = 9),
        )
        val twoDistinctPeople = listOf(
            DetectedFaceBox(left = 20, top = 120, right = 210, bottom = 380, trackingId = 9),
            DetectedFaceBox(left = 250, top = 120, right = 440, bottom = 380, trackingId = 22),
        )

        // Establish tracking on id=9
        val initial = assertNotNull(filter.evaluate(singleUser, 480, 640, timestampMs = 0L))
        assertEquals(1, initial.effectiveFaceCount)

        // 1-frame phantom flicker must NOT trigger MULTIPLE_FACES
        val flicker = assertNotNull(filter.evaluate(twoDistinctPeople, 480, 640, timestampMs = 100L))
        assertEquals(1, flicker.effectiveFaceCount)
        assertEquals(2, flicker.rawValidFaceCount)
        assertEquals(0, flicker.primaryIndex) // prefers tracked id=9

        // Returning to 1 face resets the streak
        val backToOne = assertNotNull(filter.evaluate(singleUser, 480, 640, timestampMs = 200L))
        assertEquals(1, backToOne.effectiveFaceCount)

        // Genuine 2nd person sustained across >= 5 frames and >= 450ms IS caught
        assertEquals(1, filter.evaluate(twoDistinctPeople, 480, 640, timestampMs = 1_000L)!!.effectiveFaceCount)
        assertEquals(1, filter.evaluate(twoDistinctPeople, 480, 640, timestampMs = 1_120L)!!.effectiveFaceCount)
        assertEquals(1, filter.evaluate(twoDistinctPeople, 480, 640, timestampMs = 1_240L)!!.effectiveFaceCount)
        assertEquals(1, filter.evaluate(twoDistinctPeople, 480, 640, timestampMs = 1_360L)!!.effectiveFaceCount)
        val confirmed = assertNotNull(filter.evaluate(twoDistinctPeople, 480, 640, timestampMs = 1_500L))
        assertEquals(2, confirmed.effectiveFaceCount)
    }
}
