package com.borealnetwork.facecheck.model

import kotlin.test.Test
import kotlin.test.assertEquals

class FaceCheckErrorCodeTest {

    @Test
    fun `liveness session invalid is a typed backend error`() {
        assertEquals(
            FaceCheckErrorCode.LIVENESS_SESSION_INVALID,
            FaceCheckErrorCode.fromWire("LIVENESS_SESSION_INVALID"),
        )
    }

    @Test
    fun `branch check-in and geofence wire codes map to typed enum entries`() {
        assertEquals(FaceCheckErrorCode.OUTSIDE_BRANCH_GEOFENCE, FaceCheckErrorCode.fromWire("OUTSIDE_BRANCH_GEOFENCE"))
        assertEquals(FaceCheckErrorCode.BRANCH_LOCATION_REQUIRED, FaceCheckErrorCode.fromWire("BRANCH_LOCATION_REQUIRED"))
        assertEquals(FaceCheckErrorCode.MISSING_BRANCH_TOKEN, FaceCheckErrorCode.fromWire("MISSING_BRANCH_TOKEN"))
        assertEquals(FaceCheckErrorCode.INVALID_BRANCH_TOKEN, FaceCheckErrorCode.fromWire("INVALID_BRANCH_TOKEN"))
        assertEquals(FaceCheckErrorCode.BRANCH_TOKEN_REQUIRED, FaceCheckErrorCode.fromWire("BRANCH_TOKEN_REQUIRED"))
        assertEquals(FaceCheckErrorCode.BRANCH_TOKEN_FORBIDDEN, FaceCheckErrorCode.fromWire("BRANCH_TOKEN_FORBIDDEN"))
        assertEquals(FaceCheckErrorCode.BRANCH_PAUSED, FaceCheckErrorCode.fromWire("BRANCH_PAUSED"))
    }

    @Test
    fun `device unlink and limit block wire codes map to non-retryable enum entries`() {
        assertEquals(FaceCheckErrorCode.DEVICE_UNLINKED, FaceCheckErrorCode.fromWire("DEVICE_UNLINKED"))
        assertEquals(FaceCheckErrorCode.DEVICE_BLOCKED_LIMIT, FaceCheckErrorCode.fromWire("DEVICE_BLOCKED_LIMIT"))
        assertEquals(false, FaceCheckErrorCode.DEVICE_UNLINKED.isRetryable)
        assertEquals(false, FaceCheckErrorCode.DEVICE_BLOCKED_LIMIT.isRetryable)
    }
}
