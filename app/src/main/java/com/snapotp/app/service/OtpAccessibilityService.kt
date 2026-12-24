package com.snapotp.app.service

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import com.snapotp.app.core.AppPrefs
import com.snapotp.app.core.OtpExtractor
import com.snapotp.app.core.OtpSessionStore
import kotlin.math.abs

class OtpAccessibilityService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var retryIndex = 0
    private var retryRunnable: Runnable? = null

    private val otpFieldKeywords = listOf(
        "otp", "code", "pin", "verif", "token", "sms", "passcode",
        "digit", "auth", "security", "2fa", "mfa", "one_time", "onetime"
    )

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        cancelRetries()
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onInterrupt() {
        cancelRetries()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_VIEW_FOCUSED
        ) {
            OtpSessionStore.recordForegroundPackage(pkg, packageName)
        }

        val pending = OtpSessionStore.peekPendingOtp() ?: return
        if (!AppPrefs(this).autoPasteEnabled) return
        if (pkg == packageName || OtpSessionStore.isIgnoredSystemPackage(pkg)) return

        // If we know the target package that demanded the OTP, wait until that app is back on screen
        if (pending.targetPackage != null && pending.targetPackage != pkg) {
            return
        }

        tryPastePending(pending)
    }

    fun schedulePendingPaste() {
        cancelRetries()
        retryIndex = 0
        val delays = longArrayOf(120L, 300L, 550L, 900L, 1400L, 2100L)

        val task = object : Runnable {
            override fun run() {
                val pending = OtpSessionStore.peekPendingOtp() ?: return
                if (!AppPrefs(this@OtpAccessibilityService).autoPasteEnabled) return

                val activePkg = rootInActiveWindow?.packageName?.toString()
                val ready = activePkg != null &&
                    activePkg != packageName &&
                    !OtpSessionStore.isIgnoredSystemPackage(activePkg) &&
                    (pending.targetPackage == null || pending.targetPackage == activePkg || retryIndex >= 3)

                if (ready && tryPastePending(pending)) {
                    return
                }

                retryIndex++
                if (retryIndex < delays.size) {
                    handler.postDelayed(this, delays[retryIndex] - delays[retryIndex - 1])
                } else {
                    // Fallback notice: clipboard still has the code!
                    val display = OtpExtractor.formatForDisplay(pending.code)
                    notifyUser("Copied $display — tap box to paste")
                }
            }
        }
        retryRunnable = task
        handler.postDelayed(task, delays[0])
    }

    private fun cancelRetries() {
        retryRunnable?.let { handler.removeCallbacks(it) }
        retryRunnable = null
    }

    private fun tryPastePending(pending: OtpSessionStore.PendingOtp): Boolean {
        val root = rootInActiveWindow ?: return false
        val currentPkg = root.packageName?.toString() ?: return false
        if (currentPkg == packageName || OtpSessionStore.isIgnoredSystemPackage(currentPkg)) {
            return false
        }

        val editables = mutableListOf<AccessibilityNodeInfo>()
        collectEditables(root, editables, 0)
        if (editables.isEmpty()) return false

        val code = pending.code

        // Strategy 1: Split multi-box OTP inputs (e.g. 6 separate boxes: [ ][ ][ ][ ][ ][ ])
        val splitBoxes = findSplitOtpBoxes(editables, code.length)
        if (splitBoxes != null) {
            fillSplitBoxes(splitBoxes, code)
            OtpSessionStore.consumePendingOtp()
            cancelRetries()
            notifyUser("Pasted ${OtpExtractor.formatForDisplay(code)}")
            return true
        }

        // Strategy 2: Single OTP input field
        val target = chooseBestSingleField(editables) ?: return false
        val filled = fillSingleField(target, code)
        if (filled) {
            OtpSessionStore.consumePendingOtp()
            cancelRetries()
            notifyUser("Pasted ${OtpExtractor.formatForDisplay(code)}")
            return true
        }
        return false
    }

    private fun fillSingleField(node: AccessibilityNodeInfo, code: String): Boolean {
        // Attempt focus first so app listeners (TextWatcher / Compose state) activate
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)

        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, code)
        }
        if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            return true
        }

        // Fallback: paste from clipboard if user has copy enabled
        if (AppPrefs(this).copyToClipboard) {
            return node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }
        return false
    }

    private fun fillSplitBoxes(boxes: List<AccessibilityNodeInfo>, code: String) {
        boxes.forEachIndexed { index, node ->
            val digit = code[index].toString()
            val delay = index * 45L
            if (delay == 0L) {
                setSingleChar(node, digit)
            } else {
                handler.postDelayed({
                    try {
                        node.refresh()
                        setSingleChar(node, digit)
                    } catch (_: Throwable) {
                        // Ignore stale node if screen navigated automatically
                    }
                }, delay)
            }
        }
    }

    private fun setSingleChar(node: AccessibilityNodeInfo, digit: String) {
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, digit)
        }
        node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    private fun findSplitOtpBoxes(
        editables: List<AccessibilityNodeInfo>,
        otpLength: Int
    ): List<AccessibilityNodeInfo>? {
        if (editables.size < otpLength) return null

        data class BoxInfo(val node: AccessibilityNodeInfo, val rect: Rect)

        val candidates = editables.mapNotNull { node ->
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() <= 0 || rect.height() <= 0) return@mapNotNull null

            val maxLen = node.maxTextLength
            val currentLen = node.text?.length ?: 0
            val looksSingleBox = (maxLen in 1..2) || (rect.width() <= rect.height() * 2.1f)
            if (!looksSingleBox) return@mapNotNull null
            if (currentLen > 1 && !node.isShowingHintTextCompat()) return@mapNotNull null

            BoxInfo(node, rect)
        }

        if (candidates.size < otpLength) return null

        // Group boxes sitting on roughly the same horizontal row
        val rows = mutableListOf<MutableList<BoxInfo>>()
        for (box in candidates.sortedBy { it.rect.centerY() }) {
            val cy = box.rect.centerY()
            val matchingRow = rows.firstOrNull { row ->
                val ref = row.first().rect
                abs(ref.centerY() - cy) <= (ref.height().coerceAtLeast(36))
            }
            if (matchingRow != null) {
                matchingRow.add(box)
            } else {
                rows.add(mutableListOf(box))
            }
        }

        val exactRow = rows.firstOrNull { it.size == otpLength }
        if (exactRow != null) {
            return exactRow.sortedBy { it.rect.left }.map { it.node }
        }

        return null
    }

    private fun chooseBestSingleField(editables: List<AccessibilityNodeInfo>): AccessibilityNodeInfo? {
        return editables.maxByOrNull { node ->
            var score = 0
            val meta = buildString {
                append(node.viewIdResourceName.orEmpty())
                append(' ')
                append(node.contentDescription?.toString().orEmpty())
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    append(' ')
                    append(node.hintText?.toString().orEmpty())
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    append(' ')
                    append(node.stateDescription?.toString().orEmpty())
                }
            }.lowercase()

            if (otpFieldKeywords.any { meta.contains(it) }) score += 60
            if (node.isFocused) score += 35

            val inputClass = node.inputType and InputType.TYPE_MASK_CLASS
            if (inputClass == InputType.TYPE_CLASS_NUMBER || inputClass == InputType.TYPE_CLASS_PHONE) {
                score += 25
            }

            // Avoid password fields unless explicitly labeled as otp/pin/code
            val isPassword = node.isPassword
            if (isPassword && otpFieldKeywords.none { meta.contains(it) }) {
                score -= 20
            }

            val text = node.text?.toString().orEmpty()
            val isEmpty = text.isBlank() || node.isShowingHintTextCompat()
            if (isEmpty) score += 15

            score
        }
    }

    private fun AccessibilityNodeInfo.isShowingHintTextCompat(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) isShowingHintText else false
    }

    private fun collectEditables(
        node: AccessibilityNodeInfo?,
        out: MutableList<AccessibilityNodeInfo>,
        depth: Int
    ) {
        if (node == null || depth > 24 || out.size >= 30) return
        if (node.isEditable && node.isEnabled && node.isVisibleToUser) {
            out.add(node)
        }
        val count = node.childCount
        for (i in 0 until count) {
            collectEditables(node.getChild(i), out, depth + 1)
        }
    }

    private fun notifyUser(message: String) {
        if (OtpSessionStore.isOverlayRunning) {
            OverlayService.showToast(this, message)
        } else {
            handler.post {
                Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    companion object {
        @Volatile
        private var instance: OtpAccessibilityService? = null

        fun triggerPendingPaste() {
            instance?.schedulePendingPaste()
        }
    }
}
