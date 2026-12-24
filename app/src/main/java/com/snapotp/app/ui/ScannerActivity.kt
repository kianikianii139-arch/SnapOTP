package com.snapotp.app.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.MotionEvent
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import com.google.android.material.chip.Chip
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.snapotp.app.R
import com.snapotp.app.core.AppPrefs
import com.snapotp.app.core.ClipboardHelper
import com.snapotp.app.core.OtpCandidate
import com.snapotp.app.core.OtpExtractor
import com.snapotp.app.core.OtpSessionStore
import com.snapotp.app.core.PermissionHelper
import com.snapotp.app.databinding.ActivityScannerBinding
import com.snapotp.app.service.OtpAccessibilityService
import com.snapotp.app.service.OverlayService
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class ScannerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityScannerBinding
    private lateinit var prefs: AppPrefs
    private lateinit var cameraExecutor: ExecutorService

    private val textRecognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    private val handler = Handler(Looper.getMainLooper())
    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private var torchEnabled = false

    private var targetPackage: String? = null
    private var targetAppLabel: String? = null

    private var isPausedForResult = false
    private var isCapturingPhoto = false
    private var lastAnalyzeTimeMs = 0L

    // Require 2 matching live frames before auto-locking so glare/blur doesn't misread a digit
    private var lastLiveCode: String? = null
    private var liveConfirmCount = 0

    private var selectedCode: String? = null
    private var autoSendTickRunnable: Runnable? = null
    private var autoSendRemainingMs = 0L

    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startCamera()
        } else {
            Toast.makeText(this, "Camera permission is needed to scan OTP codes.", Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private val pickPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            scanImageUri(uri)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        binding = ActivityScannerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        prefs = AppPrefs(this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE)
            ?: OtpSessionStore.lastExternalPackage
        targetAppLabel = PermissionHelper.getAppLabel(this, targetPackage)

        applyWindowInsets()
        setupUi()

        if (PermissionHelper.hasCamera(this)) {
            startCamera()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        targetPackage = intent.getStringExtra(EXTRA_TARGET_PACKAGE)
            ?: OtpSessionStore.lastExternalPackage
        targetAppLabel = PermissionHelper.getAppLabel(this, targetPackage)
        updateTargetBadge()
        resetScanner()
    }

    override fun onDestroy() {
        cancelAutoSend()
        try {
            textRecognizer.close()
        } catch (_: Throwable) {
        }
        cameraExecutor.shutdown()
        super.onDestroy()
    }

    private fun applyWindowInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.scannerRoot) { _, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topBar.updatePadding(top = bars.top + dp(10))
            binding.bottomDock.updatePadding(bottom = bars.bottom + dp(20))
            binding.resultCard.post {
                val lp = binding.resultCard.layoutParams as android.widget.FrameLayout.LayoutParams
                lp.bottomMargin = bars.bottom + dp(16)
                binding.resultCard.layoutParams = lp
            }
            insets
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupUi() {
        updateTargetBadge()

        binding.btnClose.setOnClickListener {
            finish()
        }

        binding.btnTorch.setOnClickListener {
            val cam = camera ?: return@setOnClickListener
            if (!cam.cameraInfo.hasFlashUnit()) {
                Toast.makeText(this, "Flashlight not available", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            torchEnabled = !torchEnabled
            cam.cameraControl.enableTorch(torchEnabled)
            binding.btnTorch.setImageResource(
                if (torchEnabled) R.drawable.ic_flash_on else R.drawable.ic_flash_off
            )
        }

        binding.btnGallery.setOnClickListener {
            pickPhotoLauncher.launch("image/*")
        }

        binding.btnShutter.setOnClickListener {
            captureHighResAndScan()
        }

        binding.tvLiveBadge.text = if (prefs.liveScanEnabled) "LIVE ON" else "MANUAL"
        binding.tvLiveBadge.setOnClickListener {
            prefs.liveScanEnabled = !prefs.liveScanEnabled
            binding.tvLiveBadge.text = if (prefs.liveScanEnabled) "LIVE ON" else "MANUAL"
            binding.tvLiveBadge.setTextColor(
                Color.parseColor(if (prefs.liveScanEnabled) "#5EEAD4" else "#CBD5E1")
            )
            binding.tvScanStatus.text = if (prefs.liveScanEnabled) {
                getString(R.string.scanner_hint)
            } else {
                "Tap the camera button to take a photo"
            }
        }

        binding.btnZoom1x.setOnClickListener { setZoom(1.0f) }
        binding.btnZoom15x.setOnClickListener { setZoom(1.5f) }
        binding.btnZoom2x.setOnClickListener { setZoom(2.0f) }

        binding.btnRescan.setOnClickListener {
            resetScanner()
        }

        binding.btnUseCode.setOnClickListener {
            selectedCode?.let { confirmAndReturn(it) }
        }

        // Tap anywhere on the preview to lock focus and exposure directly onto the other phone's screen
        binding.previewView.setOnTouchListener { view, event ->
            if (event.action == MotionEvent.ACTION_UP && !isPausedForResult) {
                val factory = binding.previewView.meteringPointFactory
                val point = factory.createPoint(event.x, event.y)
                val action = FocusMeteringAction.Builder(
                    point,
                    FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE
                )
                    .setAutoCancelDuration(3, TimeUnit.SECONDS)
                    .build()
                camera?.cameraControl?.startFocusAndMetering(action)
                view.performClick()
            }
            true
        }
    }

    private fun updateTargetBadge() {
        val label = targetAppLabel
        if (!label.isNullOrBlank()) {
            binding.tvTargetApp.visibility = View.VISIBLE
            binding.tvTargetApp.text = getString(R.string.scanner_target_prefix, label)
        } else {
            binding.tvTargetApp.visibility = View.GONE
        }
    }

    private fun setZoom(ratio: Float) {
        val maxZoom = camera?.cameraInfo?.zoomState?.value?.maxZoomRatio ?: 2f
        val safeRatio = ratio.coerceAtMost(maxZoom)
        camera?.cameraControl?.setZoomRatio(safeRatio)

        val active = Color.parseColor("#5EEAD4")
        val inactive = Color.parseColor("#CBD5E1")
        binding.btnZoom1x.setTextColor(if (ratio == 1.0f) active else inactive)
        binding.btnZoom15x.setTextColor(if (ratio == 1.5f) active else inactive)
        binding.btnZoom2x.setTextColor(if (ratio == 2.0f) active else inactive)
    }

    private fun startCamera() {
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            try {
                val provider = providerFuture.get()
                val preview = Preview.Builder()
                    .build()
                    .also { it.setSurfaceProvider(binding.previewView.surfaceProvider) }

                imageCapture = ImageCapture.Builder()
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                    .build()

                val analyzer = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                    .also {
                        it.setAnalyzer(cameraExecutor) { proxy ->
                            processLiveFrame(proxy)
                        }
                    }

                provider.unbindAll()
                camera = provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    preview,
                    imageCapture,
                    analyzer
                )
            } catch (e: Throwable) {
                Toast.makeText(this, "Could not start camera: ${e.message}", Toast.LENGTH_LONG).show()
                finish()
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalGetImage::class)
    private fun processLiveFrame(imageProxy: ImageProxy) {
        if (!prefs.liveScanEnabled || isPausedForResult || isCapturingPhoto) {
            imageProxy.close()
            return
        }

        val now = System.currentTimeMillis()
        if (now - lastAnalyzeTimeMs < 240L) {
            imageProxy.close()
            return
        }
        lastAnalyzeTimeMs = now

        val mediaImage = imageProxy.image
        if (mediaImage == null) {
            imageProxy.close()
            return
        }

        val inputImage = InputImage.fromMediaImage(mediaImage, imageProxy.imageInfo.rotationDegrees)
        textRecognizer.process(inputImage)
            .addOnSuccessListener { visionText ->
                if (isPausedForResult || isCapturingPhoto) return@addOnSuccessListener
                val candidates = OtpExtractor.extractCandidates(visionText.text)
                val best = candidates.firstOrNull { it.score >= 65 }

                if (best != null) {
                    if (best.code == lastLiveCode) {
                        liveConfirmCount++
                    } else {
                        lastLiveCode = best.code
                        liveConfirmCount = 1
                    }

                    // 2 consecutive identical frames = instant lock with very high accuracy
                    if (liveConfirmCount >= 2) {
                        runOnUiThread {
                            if (!isPausedForResult) {
                                showDetectedCandidates(candidates, autoSendMs = 850L)
                            }
                        }
                    } else {
                        runOnUiThread {
                            binding.tvScanStatus.text = "Checking ${OtpExtractor.formatForDisplay(best.code)}…"
                        }
                    }
                } else {
                    lastLiveCode = null
                    liveConfirmCount = 0
                    if (OtpExtractor.detectEncryptedHexToken(visionText.text) != null) {
                        runOnUiThread {
                            if (!isPausedForResult) {
                                binding.tvScanStatus.text =
                                    "Encrypted auto-fetch OTP detected.\nCannot paste manually — SIM must be in this phone."
                            }
                        }
                    }
                }
            }
            .addOnCompleteListener {
                imageProxy.close()
            }
    }

    private fun captureHighResAndScan() {
        val capture = imageCapture ?: return
        if (isCapturingPhoto || isPausedForResult) return

        isCapturingPhoto = true
        binding.ivShutterIcon.visibility = View.GONE
        binding.progressCapture.visibility = View.VISIBLE
        binding.tvScanStatus.text = getString(R.string.scanner_scanning)

        capture.takePicture(
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageCapturedCallback() {
                @OptIn(ExperimentalGetImage::class)
                override fun onCaptureSuccess(image: ImageProxy) {
                    val mediaImage = image.image
                    if (mediaImage == null) {
                        image.close()
                        endPhotoCapture()
                        return
                    }
                    val input = InputImage.fromMediaImage(mediaImage, image.imageInfo.rotationDegrees)
                    textRecognizer.process(input)
                        .addOnSuccessListener { visionText ->
                            val candidates = OtpExtractor.extractCandidates(visionText.text)
                            if (candidates.isNotEmpty()) {
                                // Single unambiguous photo match auto-sends quickly
                                val delay = if (candidates.size == 1 && candidates[0].score >= 70) 850L else 1800L
                                showDetectedCandidates(candidates, autoSendMs = delay)
                            } else {
                                binding.tvScanStatus.text =
                                    if (OtpExtractor.detectEncryptedHexToken(visionText.text) != null) {
                                        "Encrypted auto-fetch OTP detected.\nCannot paste manually — SIM must be in this phone."
                                    } else {
                                        getString(R.string.scanner_no_code)
                                    }
                            }
                        }
                        .addOnFailureListener {
                            binding.tvScanStatus.text = getString(R.string.scanner_no_code)
                        }
                        .addOnCompleteListener {
                            image.close()
                            endPhotoCapture()
                        }
                }

                override fun onError(exception: ImageCaptureException) {
                    endPhotoCapture()
                    binding.tvScanStatus.text = "Capture failed. Try again."
                }
            }
        )
    }

    private fun endPhotoCapture() {
        isCapturingPhoto = false
        binding.progressCapture.visibility = View.GONE
        binding.ivShutterIcon.visibility = View.VISIBLE
    }

    private fun scanImageUri(uri: Uri) {
        isPausedForResult = false
        binding.tvScanStatus.text = getString(R.string.scanner_scanning)
        try {
            val input = InputImage.fromFilePath(this, uri)
            textRecognizer.process(input)
                .addOnSuccessListener { visionText ->
                    val candidates = OtpExtractor.extractCandidates(visionText.text)
                    if (candidates.isNotEmpty()) {
                        showDetectedCandidates(candidates, autoSendMs = 1500L)
                    } else {
                        binding.tvScanStatus.text =
                            if (OtpExtractor.detectEncryptedHexToken(visionText.text) != null) {
                                "Encrypted auto-fetch OTP detected.\nCannot paste manually — SIM must be in this phone."
                            } else {
                                getString(R.string.scanner_no_code)
                            }
                    }
                }
                .addOnFailureListener {
                    binding.tvScanStatus.text = getString(R.string.scanner_no_code)
                }
        } catch (_: Throwable) {
            binding.tvScanStatus.text = "Could not open that image."
        }
    }

    private fun showDetectedCandidates(candidates: List<OtpCandidate>, autoSendMs: Long) {
        if (candidates.isEmpty()) return
        isPausedForResult = true
        binding.viewfinderOverlay.setLocked(true)

        if (prefs.vibrateOnFound) {
            vibrateShort()
        }

        val top = candidates.first()
        selectedCode = top.code
        binding.tvResultCode.text = OtpExtractor.formatForDisplay(top.code)

        val label = targetAppLabel
        binding.tvResultLabel.text = if (!label.isNullOrBlank() && prefs.autoPasteEnabled) {
            getString(R.string.scanner_auto_send, label)
        } else {
            getString(R.string.scanner_auto_copy, OtpExtractor.formatForDisplay(top.code))
        }

        // Show extra candidate chips if more than one possible code was found on screen
        binding.chipGroupCandidates.removeAllViews()
        if (candidates.size > 1) {
            binding.altChipsScroll.visibility = View.VISIBLE
            candidates.take(4).forEachIndexed { idx, candidate ->
                val chip = Chip(this).apply {
                    text = OtpExtractor.formatForDisplay(candidate.code)
                    isCheckable = true
                    isChecked = idx == 0
                    setTextColor(Color.WHITE)
                    setOnClickListener {
                        selectedCode = candidate.code
                        binding.tvResultCode.text = OtpExtractor.formatForDisplay(candidate.code)
                        // Pause auto-send briefly when user manually switches candidate
                        startAutoSendCountdown(1800L)
                    }
                }
                binding.chipGroupCandidates.addView(chip)
            }
        } else {
            binding.altChipsScroll.visibility = View.GONE
        }

        binding.hintContainer.visibility = View.GONE
        binding.bottomDock.visibility = View.INVISIBLE
        binding.resultCard.visibility = View.VISIBLE
        startAutoSendCountdown(autoSendMs)
    }

    private fun startAutoSendCountdown(totalMs: Long) {
        cancelAutoSend()
        autoSendRemainingMs = totalMs
        val stepMs = 40L

        val runnable = object : Runnable {
            override fun run() {
                if (!isPausedForResult || isFinishing) return
                autoSendRemainingMs -= stepMs
                val pct = ((autoSendRemainingMs.toFloat() / totalMs.toFloat()) * 100f)
                    .toInt()
                    .coerceIn(0, 100)
                binding.progressAutoSend.progress = pct

                if (autoSendRemainingMs <= 0L) {
                    selectedCode?.let { confirmAndReturn(it) }
                } else {
                    handler.postDelayed(this, stepMs)
                }
            }
        }
        autoSendTickRunnable = runnable
        binding.progressAutoSend.progress = 100
        handler.postDelayed(runnable, stepMs)
    }

    private fun cancelAutoSend() {
        autoSendTickRunnable?.let { handler.removeCallbacks(it) }
        autoSendTickRunnable = null
    }

    private fun resetScanner() {
        cancelAutoSend()
        isPausedForResult = false
        selectedCode = null
        lastLiveCode = null
        liveConfirmCount = 0
        binding.viewfinderOverlay.setLocked(false)
        binding.resultCard.visibility = View.GONE
        binding.hintContainer.visibility = View.VISIBLE
        binding.bottomDock.visibility = View.VISIBLE
        binding.tvScanStatus.text = if (prefs.liveScanEnabled) {
            getString(R.string.scanner_hint)
        } else {
            "Tap the camera button to take a photo"
        }
    }

    private fun confirmAndReturn(code: String) {
        cancelAutoSend()

        // Always save to in-memory session store so MainActivity displays it & AccessibilityService sees it
        OtpSessionStore.submitScannedOtp(
            code = code,
            targetPackage = targetPackage,
            targetAppLabel = targetAppLabel
        )

        // Backup copy to clipboard so even protected banking apps let user paste with 1 tap
        if (prefs.copyToClipboard) {
            ClipboardHelper.copyOtp(this, code, prefs.clearClipboardAfterDelay)
        }

        val accessibilityReady = PermissionHelper.isAccessibilityEnabled(this)
        if (prefs.autoPasteEnabled && accessibilityReady) {
            OtpAccessibilityService.triggerPendingPaste()
        } else {
            val formatted = OtpExtractor.formatForDisplay(code)
            val msg = "Copied $formatted — tap code box to paste"
            if (OtpSessionStore.isOverlayRunning) {
                OverlayService.showToast(this, msg)
            } else {
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        }

        // Finishing this isolated singleInstance task immediately reveals the demanding app underneath
        finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, android.R.anim.fade_out)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, android.R.anim.fade_out)
        }
    }

    private fun vibrateShort() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vm?.defaultVibrator?.vibrate(
                    VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE)
                )
            } else {
                @Suppress("DEPRECATION")
                val v = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    v?.vibrate(VibrationEffect.createOneShot(45L, VibrationEffect.DEFAULT_AMPLITUDE))
                } else {
                    @Suppress("DEPRECATION")
                    v?.vibrate(45L)
                }
            }
        } catch (_: Throwable) {
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_TARGET_PACKAGE = "extra_target_package"

        fun createLaunchIntent(context: Context, targetPackage: String?): Intent {
            return Intent(context, ScannerActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS
                if (!targetPackage.isNullOrBlank()) {
                    putExtra(EXTRA_TARGET_PACKAGE, targetPackage)
                }
            }
        }
    }
}
