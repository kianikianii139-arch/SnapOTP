package com.snapotp.app.ui

import android.Manifest
import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateUtils
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.snapotp.app.R
import com.snapotp.app.core.AppPrefs
import com.snapotp.app.core.ClipboardHelper
import com.snapotp.app.core.OtpExtractor
import com.snapotp.app.core.OtpSessionStore
import com.snapotp.app.core.PermissionHelper
import com.snapotp.app.databinding.ActivityMainBinding
import com.snapotp.app.service.OverlayService

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var prefs: AppPrefs

    private var startBubbleAfterPermissions = false

    private val cameraPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        updateUi()
        if (granted && startBubbleAfterPermissions) {
            tryStartBubble()
        } else if (!granted) {
            Toast.makeText(this, "Please allow Camera permission to scan OTPs.", Toast.LENGTH_SHORT).show()
            startBubbleAfterPermissions = false
        }
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        updateUi()
        if (startBubbleAfterPermissions) {
            tryStartBubble()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPrefs(this)
        applyWindowInsets()
        bindSwitches()
        bindActions()
    }

    override fun onResume() {
        super.onResume()
        updateUi()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.contentContainer) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.updatePadding(
                top = bars.top + dp(18),
                bottom = bars.bottom + dp(28)
            )
            insets
        }
    }

    private fun bindSwitches() {
        binding.switchAutoPaste.isChecked = prefs.autoPasteEnabled
        binding.switchLiveScan.isChecked = prefs.liveScanEnabled
        binding.switchCopyClipboard.isChecked = prefs.copyToClipboard
        binding.switchClearClipboard.isChecked = prefs.clearClipboardAfterDelay
        binding.switchVibrate.isChecked = prefs.vibrateOnFound

        binding.switchAutoPaste.setOnCheckedChangeListener { _, checked ->
            prefs.autoPasteEnabled = checked
        }
        binding.switchLiveScan.setOnCheckedChangeListener { _, checked ->
            prefs.liveScanEnabled = checked
        }
        binding.switchCopyClipboard.setOnCheckedChangeListener { _, checked ->
            prefs.copyToClipboard = checked
        }
        binding.switchClearClipboard.setOnCheckedChangeListener { _, checked ->
            prefs.clearClipboardAfterDelay = checked
        }
        binding.switchVibrate.setOnCheckedChangeListener { _, checked ->
            prefs.vibrateOnFound = checked
        }
    }

    private fun bindActions() {
        binding.btnToggleBubble.setOnClickListener {
            if (OtpSessionStore.isOverlayRunning) {
                OverlayService.stop(this)
                OtpSessionStore.isOverlayRunning = false
                updateUi()
            } else {
                startBubbleAfterPermissions = true
                tryStartBubble()
            }
        }

        binding.btnScanNow.setOnClickListener {
            startActivity(ScannerActivity.createLaunchIntent(this, null))
        }

        binding.cardPermCamera.setOnClickListener {
            if (!PermissionHelper.hasCamera(this)) {
                cameraPermLauncher.launch(Manifest.permission.CAMERA)
            } else {
                Toast.makeText(this, "Camera permission is already enabled.", Toast.LENGTH_SHORT).show()
            }
        }

        binding.cardPermOverlay.setOnClickListener {
            openOverlaySettings()
        }

        binding.cardPermAccessibility.setOnClickListener {
            openAccessibilitySettings()
        }

        binding.btnCopyLastOtp.setOnClickListener {
            val last = OtpSessionStore.lastScan ?: return@setOnClickListener
            ClipboardHelper.copyOtp(this, last.code, prefs.clearClipboardAfterDelay)
            Toast.makeText(
                this,
                "Copied ${OtpExtractor.formatForDisplay(last.code)}",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun tryStartBubble() {
        if (!PermissionHelper.hasCamera(this)) {
            cameraPermLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        if (!PermissionHelper.hasOverlay(this)) {
            Toast.makeText(this, "Turn on 'Display over other apps' for SnapOTP.", Toast.LENGTH_LONG).show()
            openOverlaySettings()
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !PermissionHelper.hasNotifications(this)) {
            notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }

        startBubbleAfterPermissions = false
        OverlayService.start(this)
        OtpSessionStore.isOverlayRunning = true
        updateUi()

        val hint = if (PermissionHelper.isAccessibilityEnabled(this)) {
            "Bubble started! Open any app and tap the floating icon."
        } else {
            "Bubble started! Tip: Enable Auto-Paste below so codes fill automatically."
        }
        Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        startActivity(intent)
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        } catch (_: Throwable) {
            Toast.makeText(this, "Open Settings → Accessibility → SnapOTP Auto-Paste", Toast.LENGTH_LONG).show()
        }
    }

    private fun updateUi() {
        val camOk = PermissionHelper.hasCamera(this)
        val overlayOk = PermissionHelper.hasOverlay(this)
        val accessOk = PermissionHelper.isAccessibilityEnabled(this)

        styleBadge(binding.badgeCamera, camOk, getString(R.string.status_needed))
        styleBadge(binding.badgeOverlay, overlayOk, getString(R.string.status_needed))
        styleBadge(binding.badgeAccessibility, accessOk, getString(R.string.status_optional))

        binding.tvRestrictedHint.visibility = if (accessOk) View.GONE else View.VISIBLE

        val running = OtpSessionStore.isOverlayRunning
        if (running) {
            binding.tvBubbleStatus.text = "Floating bubble is ON — ready over any app"
            binding.tvBubbleStatus.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
            binding.bubbleStatusDot.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_ok))
            binding.btnToggleBubble.text = getString(R.string.btn_stop_bubble)
            binding.btnToggleBubble.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_danger))
            binding.btnToggleBubble.setIconResource(R.drawable.ic_close)
        } else {
            binding.tvBubbleStatus.text = "Floating bubble is OFF"
            binding.tvBubbleStatus.setTextColor(ContextCompat.getColor(this, R.color.text_secondary))
            binding.bubbleStatusDot.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.text_muted))
            binding.btnToggleBubble.text = getString(R.string.btn_start_bubble)
            binding.btnToggleBubble.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.brand_primary))
            binding.btnToggleBubble.setIconResource(R.drawable.ic_overlay_layers)
        }

        val last = OtpSessionStore.lastScan
        if (last != null) {
            binding.cardLastOtp.visibility = View.VISIBLE
            binding.tvLastOtpCode.text = OtpExtractor.formatForDisplay(last.code)
            val ago = DateUtils.getRelativeTimeSpanString(
                last.timestampMs,
                System.currentTimeMillis(),
                DateUtils.SECOND_IN_MILLIS
            )
            binding.tvLastOtpMeta.text = if (!last.targetAppLabel.isNullOrBlank()) {
                "Last code for ${last.targetAppLabel} • $ago"
            } else {
                "Last scanned code • $ago"
            }
        } else {
            binding.cardLastOtp.visibility = View.GONE
        }
    }

    private fun styleBadge(badge: TextView, ready: Boolean, fallbackText: String) {
        if (ready) {
            badge.text = getString(R.string.status_ready)
            badge.setTextColor(ContextCompat.getColor(this, R.color.status_ok))
            badge.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_ok_bg))
        } else {
            badge.text = fallbackText
            badge.setTextColor(ContextCompat.getColor(this, R.color.status_warn))
            badge.backgroundTintList =
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.status_warn_bg))
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
