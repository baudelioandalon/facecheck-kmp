package com.borealnetwork.facecheck.net

import android.os.Build

internal actual object PlatformClientInfo {
    actual val platform: String = "android"
    actual val osVersion: String
        get() = Build.VERSION.RELEASE?.takeIf { it.isNotBlank() } ?: Build.VERSION.SDK_INT.toString()
    actual val deviceModel: String
        get() = listOfNotNull(
            Build.MANUFACTURER?.takeIf { it.isNotBlank() },
            Build.MODEL?.takeIf { it.isNotBlank() },
        ).joinToString(" ").ifBlank { "Android" }
}
