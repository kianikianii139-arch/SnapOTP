package com.snapotp.app.service

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.snapotp.app.R
import com.snapotp.app.core.AppPrefs
import com.snapotp.app.core.OtpSessionStore
import com.snapotp.app.core.PermissionHelper
import com.snapotp.app.ui.MainActivity
import com.snapotp.app.ui.ScannerActivity
import kotlin.math.abs
import kotlin.math.hypot

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private lateinit var prefs: AppPrefs
    private val handler = Handler(Looper.getMainLooper())

    private var bubbleView: View? = null
    private var bubbleParams: WindowManager.LayoutParams? = null
    private var dismissView: View? = null
    private var toastView: View? = null
    private var hideToastRunnable: Runnable? = null

    private var screenWidth = 1080
    private var screenHeight = 2200

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        prefs = AppPrefs(this)
        updateScreenSize()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOAST -> {
                val msg = intent.getStringExtra(EXTRA_TOAST_MESSAGE)
                if (!msg.isNullOrBlank()) {
                    showFloatingToast(msg)
                }
                return START_STICKY
            }
        }

        if (!PermissionHelper.hasOverlay(this)) {
            stopSelf()
            return START_NOT_STICKY
        }

        startAsForeground()
        OtpSessionStore.isOverlayRunning = true
        showBubble()
        return START_STICKY
    }

    override fun onDestroy() {
        OtpSessionStore.isOverlayRunning = false
        removeToast()
        removeDismissTarget()
        removeBubble()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startAsForeground() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm?.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        val openMainIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val scanIntent = PendingIntent.getActivity(
            this,
            1,
            ScannerActivity.createLaunchIntent(this, OtpSessionStore.lastExternalPackage),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = PendingIntent.getService(
            this,
            2,
            Intent(this, OverlayService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_scan_otp)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(getString(R.string.notif_text))
            .setContentIntent(openMainIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(R.drawable.ic_camera, getString(R.string.notif_action_scan), scanIntent)
            .addAction(R.drawable.ic_close, getString(R.string.notif_action_stop), stopIntent)
            .build()
    }

    private fun updateScreenSize() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getMetrics(metrics)
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
        }
    }

    private fun overlayWindowType(): Int {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
    }

    @SuppressLint("InflateParams", "ClickableViewAccessibility")
    private fun showBubble() {
        if (bubbleView != null) return
        updateScreenSize()

        val view = LayoutInflater.from(this).inflate(R.layout.view_overlay_bubble, null)
        val density = resources.displayMetrics.density
        val sizePx = (64 * density).toInt()
        val marginPx = (8 * density).toInt()

        val startX = if (prefs.bubbleSideRight) screenWidth - sizePx - marginPx else marginPx
        val startY = (screenHeight * prefs.bubbleYFraction).toInt().coerceIn(
            (48 * density).toInt(),
            (screenHeight - sizePx - 80 * density).toInt().coerceAtLeast(100)
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = startX
            y = startY
        }

        val touchSlop = (10 * density)
        var initialX = 0
        var initialY = 0
        var touchStartX = 0f
        var touchStartY = 0f
        var dragging = false

        view.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    updateScreenSize()
                    initialX = params.x
                    initialY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    dragging = false
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(90).start()
                    true
                }

                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - touchStartX
                    val dy = event.rawY - touchStartY
                    if (!dragging && hypot(dx.toDouble(), dy.toDouble()) > touchSlop) {
                        dragging = true
                        showDismissTarget()
                    }
                    if (dragging) {
                        params.x = (initialX + dx.toInt()).coerceIn(0, (screenWidth - v.width).coerceAtLeast(0))
                        params.y = (initialY + dy.toInt()).coerceIn(0, (screenHeight - v.height).coerceAtLeast(0))
                        safeUpdateLayout(v, params)
                        highlightDismissIfNear(event.rawX, event.rawY)
                    }
                    true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                    if (!dragging) {
                        // Tap! Launch camera scanner for the currently open app
                        openScanner()
                    } else {
                        val droppedOnDismiss = isNearDismiss(event.rawX, event.rawY)
                        removeDismissTarget()
                        if (droppedOnDismiss) {
                            stopSelf()
                        } else {
                            snapToEdge(v, params, sizePx, marginPx)
                        }
                    }
                    true
                }

                else -> false
            }
        }

        try {
            windowManager.addView(view, params)
            bubbleView = view
            bubbleParams = params
        } catch (_: Throwable) {
            stopSelf()
        }
    }

    private fun snapToEdge(view: View, params: WindowManager.LayoutParams, sizePx: Int, marginPx: Int) {
        val snapRight = params.x + sizePx / 2 >= screenWidth / 2
        params.x = if (snapRight) screenWidth - sizePx - marginPx else marginPx
        prefs.bubbleSideRight = snapRight
        prefs.bubbleYFraction = params.y.toFloat() / screenHeight.toFloat().coerceAtLeast(1f)
        safeUpdateLayout(view, params)
    }

    @SuppressLint("InflateParams")
    private fun showDismissTarget() {
        if (dismissView != null) return
        val view = LayoutInflater.from(this).inflate(R.layout.view_overlay_dismiss, null)
        val density = resources.displayMetrics.density
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (56 * density).toInt()
        }
        try {
            windowManager.addView(view, params)
            dismissView = view
        } catch (_: Throwable) {
        }
    }

    private fun isNearDismiss(rawX: Float, rawY: Float): Boolean {
        val density = resources.displayMetrics.density
        val centerX = screenWidth / 2f
        val centerY = screenHeight - (96f * density)
        return abs(rawX - centerX) < 76f * density && abs(rawY - centerY) < 92f * density
    }

    private fun highlightDismissIfNear(rawX: Float, rawY: Float) {
        val scale = if (isNearDismiss(rawX, rawY)) 1.22f else 1.0f
        dismissView?.animate()?.scaleX(scale)?.scaleY(scale)?.setDuration(80)?.start()
    }

    private fun removeDismissTarget() {
        dismissView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        dismissView = null
    }

    private fun removeBubble() {
        bubbleView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        bubbleView = null
        bubbleParams = null
    }

    @SuppressLint("InflateParams")
    private fun showFloatingToast(message: String) {
        if (!PermissionHelper.hasOverlay(this)) return
        removeToast()

        val view = LayoutInflater.from(this).inflate(R.layout.view_overlay_toast, null)
        view.findViewById<TextView>(R.id.tvOverlayToast).text = message
        val density = resources.displayMetrics.density
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (52 * density).toInt()
        }

        try {
            windowManager.addView(view, params)
            toastView = view
            val hide = Runnable { removeToast() }
            hideToastRunnable = hide
            handler.postDelayed(hide, 2500L)
        } catch (_: Throwable) {
        }
    }

    private fun removeToast() {
        hideToastRunnable?.let { handler.removeCallbacks(it) }
        hideToastRunnable = null
        toastView?.let {
            try {
                windowManager.removeView(it)
            } catch (_: Throwable) {
            }
        }
        toastView = null
    }

    private fun safeUpdateLayout(view: View, params: WindowManager.LayoutParams) {
        try {
            windowManager.updateViewLayout(view, params)
        } catch (_: Throwable) {
        }
    }

    private fun openScanner() {
        val intent = ScannerActivity.createLaunchIntent(this, OtpSessionStore.lastExternalPackage)
        startActivity(intent)
    }

    companion object {
        private const val CHANNEL_ID = "snapotp_overlay_channel"
        private const val NOTIFICATION_ID = 1001
        const val ACTION_STOP = "com.snapotp.app.ACTION_STOP_OVERLAY"
        const val ACTION_TOAST = "com.snapotp.app.ACTION_TOAST"
        const val EXTRA_TOAST_MESSAGE = "extra_toast_message"

        fun start(context: Context) {
            val intent = Intent(context, OverlayService::class.java)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, OverlayService::class.java))
        }

        fun showToast(context: Context, message: String) {
            if (!OtpSessionStore.isOverlayRunning) return
            val intent = Intent(context, OverlayService::class.java).apply {
                action = ACTION_TOAST
                putExtra(EXTRA_TOAST_MESSAGE, message)
            }
            try {
                context.startService(intent)
            } catch (_: Throwable) {
            }
        }
    }
}
