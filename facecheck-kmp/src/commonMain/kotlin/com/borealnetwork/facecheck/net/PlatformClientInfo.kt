package com.borealnetwork.facecheck.net

/** Canonical runtime metadata resolved per KMP target (`android` vs `ios`). */
internal expect object PlatformClientInfo {
    val platform: String
    val osVersion: String
    val deviceModel: String
}
