package com.snapotp.app.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OtpExtractorTest {

    @Test
    fun extractsGooglePrefixOtp() {
        val text = "G-583920 is your Google verification code."
        assertEquals("583920", OtpExtractor.extractBest(text))
    }

    @Test
    fun extractsWhatsAppHyphenatedOtp() {
        val text = "<#> Your WhatsApp code: 482-913\nYou can also tap on this link to verify your phone."
        assertEquals("482913", OtpExtractor.extractBest(text))
    }

    @Test
    fun extractsJazzCashOtpAndIgnoresPhoneAndAmount() {
        val text = """
            JazzCash 8558
            10:24 AM
            Dear Customer, your OTP is 739104 for Rs. 5000.00 transfer to 03001234567.
            Valid for 5 minutes. Do not share with anyone.
            UAN 111-124-444
        """.trimIndent()
        assertEquals("739104", OtpExtractor.extractBest(text))
    }

    @Test
    fun extractsEasypaisaFourDigitPinOtp() {
        val text = "Dear customer, 4921 is your Easypaisa verification code. Do not share this code with anyone."
        assertEquals("4921", OtpExtractor.extractBest(text))
    }

    @Test
    fun extractsBankOtpIgnoringDateAndRefId() {
        val text = """
            Meezan Bank
            24/12/2026 18:05
            Your One Time Password (OTP) is 904512 for transaction PKR 12,500.
            Ref # 8821. Valid for 3 min.
        """.trimIndent()
        assertEquals("904512", OtpExtractor.extractBest(text))
    }

    @Test
    fun extractsSadaPaySpacedDigits() {
        val text = "Your SadaPay login code is 318 472. Expires in 10 minutes."
        assertEquals("318472", OtpExtractor.extractBest(text))
    }

    @Test
    fun extractsOtpWithMinorOcrGlitch() {
        val text = "Your verification code: 48O913"
        assertEquals("480913", OtpExtractor.extractBest(text))
    }

    @Test
    fun extractsStandaloneSixDigitCodeFromCroppedPhoto() {
        val text = "847291"
        assertEquals("847291", OtpExtractor.extractBest(text))
    }

    @Test
    fun extractsSixDigitWithHyphenOnly() {
        val text = "921-405"
        assertEquals("921405", OtpExtractor.extractBest(text))
    }

    @Test
    fun ignoresPureNoisePhoneDateTimeAndYear() {
        val text = "Call us on +92 300 1234567 on 24/12/2026 at 10:30 AM. Copyright 2026."
        assertNull(OtpExtractor.extractBest(text))
    }

    @Test
    fun ignoresAmountOnlyMessage() {
        val text = "You paid Rs. 15000.00 from card ending 4321 at 14:22."
        assertNull(OtpExtractor.extractBest(text))
    }

    @Test
    fun prefersOtpOverShortcodeOrExpiry() {
        val text = "SMS to 8558 if needed. Your OTP is 615294 valid for 5 minutes."
        val candidates = OtpExtractor.extractCandidates(text)
        assertTrue(candidates.isNotEmpty())
        assertEquals("615294", candidates.first().code)
    }

    @Test
    fun rejectsSenderShortcodeAndDetectsEncryptedHexOtp() {
        val sms = """
            3737
            Your easypaisa OTP
            for 03001234567 is
            0A1B2C3D4E5F6071
            1234567890ABCDEF
            ABCDEF0123456789
            7F6E5D4C3B2A1908
        """.trimIndent()
        assertNull(OtpExtractor.extractBest(sms))
        assertEquals(64, OtpExtractor.detectEncryptedHexToken(sms)?.length)
    }

    @Test
    fun ignoresHeaderSenderShortcodeForNormalNumericOtp() {
        val sms = """
            3737
            Your OTP is 582914. Do not share with anyone.
        """.trimIndent()
        assertEquals("582914", OtpExtractor.extractBest(sms))
    }

    @Test
    fun formatsDisplayCodesProperly() {
        assertEquals("482 913", OtpExtractor.formatForDisplay("482913"))
        assertEquals("4821", OtpExtractor.formatForDisplay("4821"))
        assertEquals("1234 5678", OtpExtractor.formatForDisplay("12345678"))
    }
}
