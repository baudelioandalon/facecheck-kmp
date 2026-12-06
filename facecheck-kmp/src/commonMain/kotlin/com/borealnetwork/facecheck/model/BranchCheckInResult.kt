package com.borealnetwork.facecheck.model

import kotlinx.serialization.Serializable

/** Result of a single-frame read-only branch terminal check-in (`POST /checkin`). */
@Serializable
data class BranchCheckInResult(
    val verified: Boolean,
    val matched: Boolean,
    val operation: String,
    val verificationId: String,
    val branchId: String,
    val branchName: String,
    val similarity: Double,
    val similarityPercent: Double,
    val units: Int = 1,
    val completedAt: String,
    val reason: String? = null,
    val location: OperationLocation? = null,
    val subjectDisplayName: String? = null,
    val subjectPhotoUrl: String? = null,
    val deviceId: String? = null,
    val deviceAlias: String? = null,
)

/** Circular geofence rule configured on a branch. */
@Serializable
data class BranchGeofence(
    val latitude: Double,
    val longitude: Double,
    val radiusMeters: Int,
)

/** Metadata returned by `GET /branchBootstrap` for a paired terminal. */
@Serializable
data class BranchBootstrap(
    val version: String,
    val branchId: String,
    val branchName: String,
    val appId: String,
    val companyId: String? = null,
    val mode: String,
    val appName: String,
    val branding: FaceCheckBranding,
    val geofence: BranchGeofence? = null,
)
