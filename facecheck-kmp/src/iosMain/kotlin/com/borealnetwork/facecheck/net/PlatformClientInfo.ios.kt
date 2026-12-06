package com.borealnetwork.facecheck.net

import platform.UIKit.UIDevice

internal actual object PlatformClientInfo {
    actual val platform: String = "ios"
    actual val osVersion: String
        get() = UIDevice.currentDevice.systemVersion.ifBlank { "iOS" }
    actual val deviceModel: String
        get() = UIDevice.currentDevice.model.ifBlank { "iPhone" }
}
