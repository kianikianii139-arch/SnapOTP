package com.snapotp.app.core

import android.content.Context
import android.content.SharedPreferences

class AppPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("snapotp_prefs", Context.MODE_PRIVATE)

    var autoPasteEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PASTE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_PASTE, value).apply()

    var liveScanEnabled: Boolean
        get() = prefs.getBoolean(KEY_LIVE_SCAN, true)
        set(value) = prefs.edit().putBoolean(KEY_LIVE_SCAN, value).apply()

    var copyToClipboard: Boolean
        get() = prefs.getBoolean(KEY_COPY_CLIPBOARD, true)
        set(value) = prefs.edit().putBoolean(KEY_COPY_CLIPBOARD, value).apply()

    var clearClipboardAfterDelay: Boolean
        get() = prefs.getBoolean(KEY_CLEAR_CLIPBOARD, true)
        set(value) = prefs.edit().putBoolean(KEY_CLEAR_CLIPBOARD, value).apply()

    var vibrateOnFound: Boolean
        get() = prefs.getBoolean(KEY_VIBRATE, true)
        set(value) = prefs.edit().putBoolean(KEY_VIBRATE, value).apply()

    var bubbleSideRight: Boolean
        get() = prefs.getBoolean(KEY_BUBBLE_RIGHT, true)
        set(value) = prefs.edit().putBoolean(KEY_BUBBLE_RIGHT, value).apply()

    var bubbleYFraction: Float
        get() = prefs.getFloat(KEY_BUBBLE_Y, 0.42f)
        set(value) = prefs.edit().putFloat(KEY_BUBBLE_Y, value.coerceIn(0.08f, 0.88f)).apply()

    companion object {
        private const val KEY_AUTO_PASTE = "auto_paste"
        private const val KEY_LIVE_SCAN = "live_scan"
        private const val KEY_COPY_CLIPBOARD = "copy_clipboard"
        private const val KEY_CLEAR_CLIPBOARD = "clear_clipboard"
        private const val KEY_VIBRATE = "vibrate"
        private const val KEY_BUBBLE_RIGHT = "bubble_right"
        private const val KEY_BUBBLE_Y = "bubble_y"
    }
}
