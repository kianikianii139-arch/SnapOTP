package com.snapotp.app.core

/**
 * In-memory session store shared between the AccessibilityService, OverlayService,
 * ScannerActivity, and MainActivity.
 *
 * Nothing here is ever written to disk, ensuring OTP codes never persist after use.
 */
object OtpSessionStore {

    private const val PENDING_TTL_MS = 20_000L

    data class PendingOtp(
        val code: String,
        val targetPackage: String?,
        val createdAtMs: Long,
        var pasted: Boolean = false
    )

    data class LastScan(
        val code: String,
        val targetAppLabel: String?,
        val timestampMs: Long
    )

    @Volatile
    var lastExternalPackage: String? = null
        private set

    @Volatile
    private var pendingOtp: PendingOtp? = null

    @Volatile
    var lastScan: LastScan? = null
        private set

    @Volatile
    var isOverlayRunning: Boolean = false

    fun recordForegroundPackage(packageName: String, ownPackageName: String) {
        if (packageName == ownPackageName) return
        if (isIgnoredSystemPackage(packageName)) return
        lastExternalPackage = packageName
    }

    fun submitScannedOtp(
        code: String,
        targetPackage: String?,
        targetAppLabel: String?
    ) {
        val now = System.currentTimeMillis()
        lastScan = LastScan(
            code = code,
            targetAppLabel = targetAppLabel,
            timestampMs = now
        )
        pendingOtp = PendingOtp(
            code = code,
            targetPackage = targetPackage,
            createdAtMs = now
        )
    }

    fun peekPendingOtp(): PendingOtp? {
        val pending = pendingOtp ?: return null
        if (pending.pasted) return null
        if (System.currentTimeMillis() - pending.createdAtMs > PENDING_TTL_MS) {
            pendingOtp = null
            return null
        }
        return pending
    }

    fun consumePendingOtp(): PendingOtp? {
        val pending = peekPendingOtp() ?: return null
        pending.pasted = true
        pendingOtp = null
        return pending
    }

    fun clearPendingOtp() {
        pendingOtp = null
    }

    fun isIgnoredSystemPackage(packageName: String): Boolean {
        if (packageName.isBlank()) return true
        val lower = packageName.lowercase()
        return lower == "com.android.systemui" ||
            lower == "android" ||
            lower.contains("inputmethod") ||
            lower.contains(".honeyboard") ||
            lower.contains("gboard") ||
            lower.contains("swiftkey") ||
            lower.contains("launcher") ||
            lower.contains("permissioncontroller") ||
            lower.contains("packageinstaller")
    }
}
