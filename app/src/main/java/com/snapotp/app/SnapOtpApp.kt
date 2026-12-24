package com.snapotp.app

import android.app.Application
import com.google.android.material.color.DynamicColors

class SnapOtpApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Keep brand teal colors consistent across devices rather than overriding with wallpaper colors
        // DynamicColors is intentionally not applied so the security/utility UI stays high-contrast.
    }
}
