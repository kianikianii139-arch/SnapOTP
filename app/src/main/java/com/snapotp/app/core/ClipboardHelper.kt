package com.snapotp.app.core

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

object ClipboardHelper {

    private const val CLEAR_DELAY_MS = 60_000L
    private const val CLIP_LABEL = "SnapOTP Code"

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingClearRunnable: Runnable? = null

    fun copyOtp(context: Context, code: String, autoClear: Boolean) {
        val appContext = context.applicationContext
        val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = ClipData.newPlainText(CLIP_LABEL, code)

        // Mark clipboard item sensitive on Android 13+ so it isn't shown in plain text overlays.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)

        pendingClearRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingClearRunnable = null

        if (autoClear) {
            val clearTask = Runnable {
                try {
                    val current = cm.primaryClip?.getItemAt(0)?.text?.toString()
                    if (current == code) {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            cm.clearPrimaryClip()
                        } else {
                            cm.setPrimaryClip(ClipData.newPlainText("", ""))
                        }
                    }
                } catch (_: Throwable) {
                    // Ignore OEM clipboard restrictions in background
                }
            }
            pendingClearRunnable = clearTask
            mainHandler.postDelayed(clearTask, CLEAR_DELAY_MS)
        }
    }
}
