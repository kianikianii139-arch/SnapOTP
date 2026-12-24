package com.snapotp.app.core

import java.util.Locale

data class OtpCandidate(
    val code: String,
    val score: Int,
    val reason: String
)

/**
 * Pure Kotlin OTP extraction engine designed for photographing SMS messages on another phone.
 *
 * Handles:
 * - Standard 4-to-8 digit OTPs ("Your OTP is 847291")
 * - Google prefix codes ("G-583920 is your Google verification code")
 * - Hyphenated/spaced codes ("WhatsApp code: 482-913", "code: 48 92 10")
 * - Pakistani & global bank/wallet SMS formats (JazzCash, Easypaisa, HBL, Meezan, SadaPay, NayaPay, UBL)
 * - Minor OCR glitches on clearly OTP-labeled tokens (e.g. O -> 0, I/l -> 1)
 *
 * Rejects common false positives:
 * - Phone numbers (+92300..., 0300..., 021-111-...)
 * - Currency/amounts (Rs. 5000, PKR 12500, 1000.00)
 * - Dates (24/12/2026, 2026-12-24) and years (2024..2035 when unlabeled)
 * - Times (10:05, 18:30:00)
 * - Durations ("valid for 5 minutes", "in 10 min")
 * - Helpline/SMS shortcodes ("call 111-222-333", "SMS to 8558")
 */
object OtpExtractor {

    private val strongKeywords = listOf(
        "otp", "one time password", "one-time password", "onetime password",
        "verification code", "verify code", "security code", "login code",
        "auth code", "authentication code", "confirmation code", "confirm code",
        "reset code", "passcode", "pin code", "mpin", "2fa", "tpin",
        "secret code", "access code", "whatsapp code", "telegram code",
        "google verification", "verification pin", "tasdeeqi code"
    )

    private val mediumKeywords = listOf(
        "code", "pin", "verify", "verification", "login", "sign in", "signin",
        "password", "pass", "token", "secret", "confirm", "enter", "use",
        "valid for", "expire", "expires", "do not share", "never share"
    )

    private val negativeBeforeKeywords = listOf(
        "rs", "rs.", "pkr", "usd", "eur", "gbp", "inr", "aed",
        "amount", "amt", "balance", "bal", "paid", "debited", "credited",
        "fee", "charge", "total", "limit",
        "call", "helpline", "dial", "contact", "toll", "uan", "sms to", "send to",
        "trx", "txn", "tid", "ref", "reference", "receipt", "order", "invoice",
        "account", "acct", "a/c", "iban", "card", "ending", "wallet", "cnic",
        "mob", "mobile", "phone", "tel", "cell", "from", "to", "number", "no."
    )

    private val negativeAfterUnits = listOf(
        "min", "mins", "minute", "minutes", "sec", "secs", "second", "seconds",
        "hr", "hrs", "hour", "hours", "day", "days", "month", "months", "year",
        "am", "pm", "pkr", "rs", "usd", "%"
    )

    // Matches: G-123456, OTP-948271, 482-913, 123 456, or plain 4-8 digit tokens (plus safe OCR lookalikes near labels)
    private val prefixedCodeRegex = Regex(
        """(?i)\b(?:G|OTP|PIN|CODE)[-:\s]+([0-9OlI]{4,8})\b"""
    )

    private val hyphenatedOtpRegex = Regex(
        """(?<![\d+])(\d{3})[-\s](\d{3})(?!\d)|(?<![\d+])(\d{4})[-\s](\d{4})(?!\d)|(?<![\d+])(\d{2})[-\s](\d{2})[-\s](\d{2})(?!\d)"""
    )

    private val plainDigitRegex = Regex(
        """(?<![\dA-Za-z+])(\d{4,8})(?![\dA-Za-z])"""
    )

    private val labeledOcrTokenRegex = Regex(
        """(?i)(?:otp|code|pin|passcode|token|verification|verify)(?:\s+(?:is|no\.?|number|#))?[:\s=-]{1,4}([0-9OolI|SB]{4,8})(?![\dA-Za-z])"""
    )

    // Mask out URLs, dates, times, and phone numbers so we don't extract pieces of them.
    private val timeRegex = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?(?:\s*[ap]m)?\b""", RegexOption.IGNORE_CASE)
    private val dateRegex = Regex("""\b\d{1,4}[/\-.]\d{1,2}[/\-.]\d{2,4}\b""")
    private val phoneRegex = Regex("""(?:\+?\d{1,3}[-\s]?)?\(?\d{3,4}\)?[-\s]?\d{3,4}[-\s]?\d{3,4}\b""")
    private val decimalMoneyRegex = Regex("""(?i)(?:rs\.?|pkr|usd|\$|£|€)\s*\d[\d,]*(?:\.\d{1,2})?""")
    private val trailingDecimalRegex = Regex("""\b\d[\d,]*\.\d{1,2}\b""")
    private val urlRegex = Regex("""https?://\S+|www\.\S+""", RegexOption.IGNORE_CASE)

    private val knownSenderShortcodes = setOf(
        "3737", "8558", "8559", "8287", "8116", "8333", "8383",
        "8726", "9999", "8001", "8000", "3232", "4444"
    )

    // Detects wrapped long uppercase/lowercase hex lines (e.g., Easypaisa's 64-char encrypted auto-fetch OTP)
    private val hexChunkRegex = Regex("""(?i)\b[0-9A-F]{12,}\b""")

    /**
     * Detects a long encrypted hex OTP token (like Easypaisa's 64-character auto-fetch SMS).
     * Returns the joined hex string when found, or null for normal numeric OTP messages.
     */
    fun detectEncryptedHexToken(rawText: String): String? {
        if (rawText.isBlank()) return null
        val normalized = rawText.replace("\r\n", "\n")
        val chunks = hexChunkRegex.findAll(normalized)
            .map { it.value }
            .filter { token ->
                val hasLetter = token.any { it in 'A'..'F' || it in 'a'..'f' }
                val hasDigit = token.any { it.isDigit() }
                hasLetter && hasDigit
            }
            .toList()
        if (chunks.isEmpty()) return null
        val combined = chunks.joinToString("")
        return if (combined.length >= 24) combined else null
    }

    /**
     * Extracts ranked OTP candidates from raw OCR text.
     * The first element is the most likely OTP code.
     */
    fun extractCandidates(rawText: String): List<OtpCandidate> {
        if (rawText.isBlank()) return emptyList()

        val normalized = rawText
            .replace('\u2013', '-')
            .replace('\u2014', '-')
            .replace('\u00A0', ' ')
            .replace("\r\n", "\n")

        // Never pick sender shortcodes (e.g., 3737, 8558) when the message carries an encrypted hex auto-fetch token
        if (detectEncryptedHexToken(normalized) != null) {
            return emptyList()
        }

        val lowerFull = normalized.lowercase(Locale.US)
        val hasStrongGlobal = strongKeywords.any { lowerFull.contains(it) }
        val hasMediumGlobal = mediumKeywords.any { lowerFull.contains(it) }

        val masked = maskNoise(normalized)
        val scores = LinkedHashMap<String, OtpCandidate>()

        fun record(code: String, score: Int, reason: String) {
            if (code.length !in 4..8 || !code.all { it.isDigit() }) return
            val existing = scores[code]
            if (existing == null || score > existing.score) {
                scores[code] = OtpCandidate(code, score, reason)
            }
        }

        // 1. Prefixed codes like "G-583920", "OTP-123456", "Code: 847291"
        prefixedCodeRegex.findAll(masked).forEach { match ->
            val rawToken = match.groupValues[1]
            val fixed = fixOcrDigits(rawToken) ?: return@forEach
            val prefix = match.value.substringBefore(rawToken).trim().uppercase(Locale.US)
            var score = when {
                prefix.startsWith("G") && fixed.length == 6 -> 115
                prefix.startsWith("OTP") -> 120
                prefix.startsWith("CODE") -> 105
                else -> 95
            }
            if (fixed.length == 6) score += 10
            if (isLikelyUnlabeledYear(fixed) && !prefix.startsWith("OTP")) score -= 35
            record(fixed, score, "Prefixed ($prefix)")
        }

        // 2. Directly labeled tokens allowing minor OCR lookalikes (O->0, l/I->1, S->5, B->8)
        labeledOcrTokenRegex.findAll(masked).forEach { match ->
            val rawToken = match.groupValues[1]
            val fixed = fixOcrDigits(rawToken) ?: return@forEach
            var score = 100
            score += contextScore(lowerFull, match.range.first, match.range.last + 1, fixed, hasStrongGlobal, hasMediumGlobal)
            if (fixed.length == 6) score += 10
            record(fixed, score, "Labeled OTP")
        }

        // 3. Hyphenated / grouped codes like "482-913", "123 456", "48 92 10"
        hyphenatedOtpRegex.findAll(masked).forEach { match ->
            val digits = match.value.filter { it.isDigit() }
            if (digits.length !in 4..8) return@forEach
            val ctx = contextScore(lowerFull, match.range.first, match.range.last + 1, digits, hasStrongGlobal, hasMediumGlobal)
            // Avoid matching things like "202 512" phone fragments if negative context is right before
            if (ctx <= -40) return@forEach
            var score = 70 + ctx
            if (digits.length == 6) score += 15
            if (match.value.contains('-')) score += 12
            record(digits, score, "Grouped digits")
        }

        // 4. Plain 4-8 digit tokens (e.g. standalone large OTP or inside sentence)
        plainDigitRegex.findAll(masked).forEach { match ->
            val digits = match.groupValues[1]
            if (isTrivialNoise(lowerFull, match.range.first, match.range.last + 1)) {
                return@forEach
            }
            val ctx = contextScore(lowerFull, match.range.first, match.range.last + 1, digits, hasStrongGlobal, hasMediumGlobal)
            var score = 45 + ctx
            score += lengthBonus(digits.length)

            // Bonus if token appears on its own line (common when SMS displays OTP in huge bold digits)
            if (isStandaloneOnLine(normalized, match.range.first, match.range.last + 1)) {
                score += 22
            }

            // Penalize bare years unless strongly labeled as OTP
            if (isLikelyUnlabeledYear(digits) && ctx < 30) {
                score -= 55
            }

            // Penalize all-same-digit placeholders like "0000" or "999999" unless strongly labeled
            if (digits.toSet().size == 1 && ctx < 30) {
                score -= 30
            }

            record(digits, score, "Digit token")
        }

        return scores.values
            .filter { it.score >= 30 }
            .sortedWith(compareByDescending<OtpCandidate> { it.score }.thenByDescending { it.code.length == 6 })
    }

    /**
     * Convenience helper returning the top OTP candidate, or null if none meets the confidence threshold.
     */
    fun extractBest(rawText: String, minScore: Int = 55): String? {
        return extractCandidates(rawText).firstOrNull { it.score >= minScore }?.code
    }

    /**
     * Formats an OTP for easy human verification (e.g., "482913" -> "482 913").
     */
    fun formatForDisplay(code: String): String {
        return when (code.length) {
            6 -> "${code.substring(0, 3)} ${code.substring(3)}"
            8 -> "${code.substring(0, 4)} ${code.substring(4)}"
            else -> code
        }
    }

    private fun maskNoise(input: String): String {
        var text = input
        text = urlRegex.replace(text) { " ".repeat(it.value.length) }
        text = decimalMoneyRegex.replace(text) { " ".repeat(it.value.length) }
        text = trailingDecimalRegex.replace(text) { " ".repeat(it.value.length) }
        text = dateRegex.replace(text) { " ".repeat(it.value.length) }
        text = timeRegex.replace(text) { " ".repeat(it.value.length) }
        // Only mask phone numbers with >= 9 total digits (so we never wipe 6-digit OTPs)
        text = phoneRegex.replace(text) { match ->
            val digitCount = match.value.count { it.isDigit() }
            if (digitCount >= 9) " ".repeat(match.value.length) else match.value
        }
        return text
    }

    private fun contextScore(
        lowerFull: String,
        start: Int,
        end: Int,
        digits: String,
        hasStrongGlobal: Boolean,
        hasMediumGlobal: Boolean
    ): Int {
        var score = 0
        val beforeStart = (start - 48).coerceAtLeast(0)
        val afterEnd = (end + 36).coerceAtMost(lowerFull.length)
        val before = lowerFull.substring(beforeStart, start)
        val window = lowerFull.substring(beforeStart, afterEnd)

        // Immediate before context check (strongest signal for false positives vs real OTPs)
        val tightBefore = lowerFull.substring((start - 20).coerceAtLeast(0), start).trimEnd()
        val tightAfter = lowerFull.substring(end, (end + 14).coerceAtMost(lowerFull.length)).trimStart()

        if (strongKeywords.any { window.contains(it) }) {
            score += 40
        } else if (mediumKeywords.any { window.contains(it) }) {
            score += 22
        } else if (hasStrongGlobal) {
            score += 12
        } else if (hasMediumGlobal) {
            score += 6
        }

        // Extra boost if keyword sits right before or right after the digits
        if (strongKeywords.any { tightBefore.endsWith(it) || tightBefore.contains(it) }) {
            score += 20
        }
        if (tightBefore.endsWith("is") || tightBefore.endsWith(":") || tightBefore.endsWith("=")) {
            score += 12
        }
        if (tightAfter.startsWith("is your") || tightAfter.startsWith("is the")) {
            score += 28
        }

        // Negative signals immediately before the number
        val lastWordBefore = tightBefore
            .split(Regex("""[\s:,\-()]+"""))
            .lastOrNull { it.isNotBlank() }
            .orEmpty()
        if (negativeBeforeKeywords.any { lastWordBefore == it || tightBefore.endsWith(" $it") || tightBefore.endsWith("$it:") }) {
            score -= 55
        }
        if (tightBefore.endsWith("#") && (before.contains("ref") || before.contains("order") || before.contains("ticket"))) {
            score -= 50
        }

        // Negative signals right after the number (e.g., "5 minutes", "12 am")
        val firstWordAfter = tightAfter
            .split(Regex("""[\s.,;!?)(\-]+"""))
            .firstOrNull { it.isNotBlank() }
            .orEmpty()
        if (negativeAfterUnits.contains(firstWordAfter)) {
            score -= 60
        }

        // 9+ digit neighbor check (if part of longer number separated by slash or comma)
        if (tightBefore.endsWith(",") || tightAfter.startsWith(",")) {
            score -= 35
        }

        // Slightly reward Pakistani SMS phrasing like "do not share this code"
        if (digits.length in 4..6 && (lowerFull.contains("do not share") || lowerFull.contains("valid for"))) {
            score += 10
        }

        return score
    }

    private fun isTrivialNoise(lowerFull: String, start: Int, end: Int): Boolean {
        val after = lowerFull.substring(end, (end + 12).coerceAtMost(lowerFull.length)).trimStart()
        val before = lowerFull.substring((start - 12).coerceAtLeast(0), start).trimEnd()
        // Ignore postal-like or time-of-day fragments
        if (after.startsWith("am") || after.startsWith("pm")) return true
        if (before.endsWith("call") || before.endsWith("dial") || before.endsWith("uan")) return true
        // Ignore numbers attached to currency symbol
        if (before.endsWith("$") || before.endsWith("rs") || before.endsWith("rs.")) return true
        // Check obvious "card ending 1234"
        if (before.endsWith("ending") || before.endsWith("ends") || before.endsWith("xxxx") || before.endsWith("****")) {
            return true
        }
        return false
    }

    private fun isStandaloneOnLine(original: String, start: Int, end: Int): Boolean {
        val lineStart = original.lastIndexOf('\n', (start - 1).coerceAtLeast(0)).let { if (it < 0) 0 else it + 1 }
        val lineEnd = original.indexOf('\n', end).let { if (it < 0) original.length else it }
        val line = original.substring(lineStart, lineEnd).trim()
        return line.length <= 10 && line.any { it.isDigit() }
    }

    private fun isSenderShortcodeHeader(original: String, digits: String, start: Int, end: Int): Boolean {
        if (!isStandaloneOnLine(original, start, end)) return false
        val before = original.substring(0, start).trim()
        val after = original.substring(end).trim()
        // Known Pakistani bank/wallet shortcodes appearing on a standalone header line
        if (digits in knownSenderShortcodes && after.isNotEmpty()) return true
        // Any bare 4-digit line right at the top of an SMS message before body text ("Your ...", "Dear ...")
        if (before.isEmpty() && digits.length == 4 && after.length >= 12) return true
        return false
    }

    private fun isLikelyUnlabeledYear(digits: String): Boolean {
        if (digits.length != 4) return false
        val value = digits.toIntOrNull() ?: return false
        return value in 1990..2035
    }

    private fun lengthBonus(length: Int): Int = when (length) {
        6 -> 18
        4 -> 10
        5 -> 8
        8 -> 4
        7 -> 2
        else -> 0
    }

    private fun fixOcrDigits(raw: String): String? {
        val sb = StringBuilder(raw.length)
        var substitutions = 0
        for (ch in raw) {
            when (ch) {
                in '0'..'9' -> sb.append(ch)
                'O', 'o' -> { sb.append('0'); substitutions++ }
                'I', 'l', '|' -> { sb.append('1'); substitutions++ }
                'S' -> { sb.append('5'); substitutions++ }
                'B' -> { sb.append('8'); substitutions++ }
                else -> return null
            }
        }
        // Only trust small OCR repairs so ordinary words like "SOIL" never become codes.
        if (substitutions > 1 || (raw.length <= 4 && substitutions > 0 && raw.none { it.isDigit() })) {
            return null
        }
        return sb.toString()
    }
}
