package com.example.data

import com.example.network.AuditSeverity
import com.example.network.WebsiteAuditor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.net.InetAddress

@RunWith(RobolectricTestRunner::class)
class CoreLogicTest {

    @Before
    fun setUp() {
        IncomingMessageStore.clearAll()
    }

    private fun message(id: String, text: String, timestamp: Long) = IncomingMessage(
        id = id,
        notificationKey = "key_$id",
        packageName = "com.whatsapp",
        appLabel = "WhatsApp",
        sender = "Amit",
        text = text,
        timestampMillis = timestamp
    )

    @Test
    fun duplicateWithinWindowIsRejected() {
        assertTrue(IncomingMessageStore.onMessageReceived(message("1", "Hello", 10_000L)))
        assertFalse(IncomingMessageStore.onMessageReceived(message("2", "Hello", 15_000L)))
        assertEquals(1, IncomingMessageStore.messages.value.size)
    }

    @Test
    fun olderTimestampOutsideWindowIsNotTreatedAsDuplicate() {
        assertTrue(IncomingMessageStore.onMessageReceived(message("1", "Hello", 100_000L)))
        assertTrue(IncomingMessageStore.onMessageReceived(message("2", "Hello", 10_000L)))
        assertEquals(2, IncomingMessageStore.messages.value.size)
    }

    @Test
    fun mobileActionSurvivesJsonRoundTrip() {
        val original = MobileAction(
            type = DeviceActionType.SET_ALARM,
            title = "Alarm 07:00",
            summary = "Set morning alarm",
            hour = 7,
            minute = 0,
            message = "Wake up"
        )
        val restored = MobileAction.fromJsonString(original.toJsonString())
        assertEquals(original, restored)
    }

    @Test
    fun invalidActionTypeMapsToNone() {
        assertEquals(DeviceActionType.NONE, DeviceActionType.fromWireName("UNKNOWN_ACTION"))
        assertEquals(DeviceActionType.SET_TIMER, DeviceActionType.fromWireName("set_timer"))
        assertNull(MobileAction.fromJsonString("{\"type\":\"NONE\"}"))
    }

    @Test
    fun wakeWordMatchesStandaloneAndExtractsCommand() {
        val exact = WakeWordStore.matchWakePhrase("Hey Saathi", "Saathi")
        assertEquals("", exact?.commandAfter)

        val inline = WakeWordStore.matchWakePhrase("Sathi, flashlight on karo", "Saathi")
        assertEquals("flashlight on karo", inline?.commandAfter)

        val hindi = WakeWordStore.matchWakePhrase("ओके साथी यूट्यूब खोलो", "Saathi")
        assertEquals("यूट्यूब खोलो", hindi?.commandAfter)

        val custom = WakeWordStore.matchWakePhrase("Jarvis alarm lagao", "Jarvis")
        assertEquals("alarm lagao", custom?.commandAfter)

        assertNull(WakeWordStore.matchWakePhrase("Aaj mausam kaisa hai", "Saathi"))
    }

    @Test
    fun detectsRunnableHtmlMiniApps() {
        assertTrue(com.example.ui.components.isRunnableHtml("html", "<html><body>Hi</body></html>"))
        assertTrue(com.example.ui.components.isRunnableHtml("code", "<!DOCTYPE html><script>console.log(1)</script>"))
        assertTrue(com.example.ui.components.isRunnableHtml("javascript", "<canvas id='g'></canvas><script></script>"))
        assertFalse(com.example.ui.components.isRunnableHtml("python", "print('hello world')"))
    }

    @Test
    fun websiteAuditorValidatesUrlsAndBlocksUnsafeTargets() {
        assertEquals("https://example.com/", WebsiteAuditor.normalizeUrl("example.com"))
        assertEquals("https://example.com/path", WebsiteAuditor.normalizeUrl("https://example.com/path"))
        assertNull(WebsiteAuditor.normalizeUrl("javascript:alert(1)"))
        assertNull(WebsiteAuditor.normalizeUrl("file:///etc/passwd"))
        assertNull(WebsiteAuditor.normalizeUrl("https://user:pass@example.com"))
        assertNull(WebsiteAuditor.normalizeUrl("localhost"))

        assertTrue(WebsiteAuditor.isBlockedIpAddress(InetAddress.getByName("127.0.0.1")))
        assertTrue(WebsiteAuditor.isBlockedIpAddress(InetAddress.getByName("10.0.0.5")))
        assertTrue(WebsiteAuditor.isBlockedIpAddress(InetAddress.getByName("169.254.169.254")))
        assertTrue(WebsiteAuditor.isBlockedIpAddress(InetAddress.getByName("192.168.1.10")))
        assertTrue(WebsiteAuditor.isBlockedIpAddress(InetAddress.getByName("172.16.0.1")))
        assertFalse(WebsiteAuditor.isBlockedIpAddress(InetAddress.getByName("93.184.216.34")))
    }

    @Test
    fun websiteAuditorExtractsUrlAndDetectsHtmlIssues() {
        assertEquals(
            "https://example.com/",
            WebsiteAuditor.extractAuditUrlFromPrompt("https://example.com bug dhundo")
        )
        assertEquals(
            "https://example.com/",
            WebsiteAuditor.extractAuditUrlFromPrompt("https://example.com")
        )
        assertNull(WebsiteAuditor.extractAuditUrlFromPrompt("WhatsApp par https://example.com bhej do"))

        val findings = WebsiteAuditor.analyzeResponse(
            finalUrl = "https://example.com/",
            statusCode = 200,
            responseTimeMs = 3000L,
            bodySizeBytes = 1024,
            contentType = "text/html",
            redirectCount = 0,
            headers = emptyMap(),
            html = "<html><body><img src=\"http://insecure.example/a.png\"></body></html>"
        )
        assertTrue(findings.any { it.severity == AuditSeverity.CRITICAL && "Mixed content" in it.title })
        assertTrue(findings.any { it.category == "SEO" && "<title>" in it.title })
        assertTrue(findings.any { it.category == "Mobile" && "Viewport" in it.title })
        assertTrue(findings.any { it.category == "Accessibility" && "alt text" in it.title })
    }

    @Test
    fun appLanguageMapsValidCodesAndFallsBackToAuto() {
        assertEquals(AppLanguage.HINDI, AppLanguage.fromCode("hi"))
        assertEquals(AppLanguage.HINGLISH, AppLanguage.fromCode("HINGLISH"))
        assertEquals(AppLanguage.MARATHI, AppLanguage.fromCode("mr"))
        assertEquals(AppLanguage.AUTO, AppLanguage.fromCode("unknown"))
        assertEquals(AppLanguage.AUTO, AppLanguage.fromCode(null))
        assertEquals("hi-IN", AppLanguage.HINDI.speechLocale)
    }

    @Test
    fun markAndCheckShouldAnnouncePreventsRepeatedVoicePrompts() {
        val first = message("m1", "Kahan ho?", 100_000L)
        val repostSameText = message("m2", "Kahan ho?", 145_000L)
        val sameIdAgain = message("m1", "Kahan ho?", 900_000L)
        val muchLaterSameText = message("m3", "Kahan ho?", 500_000L)

        assertTrue(IncomingMessageStore.markAndCheckShouldAnnounce(first))
        assertFalse(IncomingMessageStore.markAndCheckShouldAnnounce(repostSameText))
        assertFalse(IncomingMessageStore.markAndCheckShouldAnnounce(sameIdAgain))
        assertTrue(IncomingMessageStore.markAndCheckShouldAnnounce(muchLaterSameText))
    }

    @Test
    fun parseReplyConfirmationHandlesYesNoInlineAndUnclear() {
        assertEquals(ReplyConfirmation.No, IncomingMessageStore.parseReplyConfirmation("no"))
        assertEquals(ReplyConfirmation.No, IncomingMessageStore.parseReplyConfirmation("nahi"))
        assertEquals(ReplyConfirmation.No, IncomingMessageStore.parseReplyConfirmation("Rehne do"))
        assertEquals(ReplyConfirmation.No, IncomingMessageStore.parseReplyConfirmation("नहीं"))
        assertEquals(ReplyConfirmation.No, IncomingMessageStore.parseReplyConfirmation("skip"))

        assertEquals(ReplyConfirmation.Yes(""), IncomingMessageStore.parseReplyConfirmation("yes"))
        assertEquals(ReplyConfirmation.Yes(""), IncomingMessageStore.parseReplyConfirmation("Haan ji"))
        assertEquals(ReplyConfirmation.Yes(""), IncomingMessageStore.parseReplyConfirmation("हाँ"))
        assertEquals(
            ReplyConfirmation.Yes("main aa raha hoon"),
            IncomingMessageStore.parseReplyConfirmation("yes main aa raha hoon")
        )
        assertEquals(
            ReplyConfirmation.Yes("5 minute me"),
            IncomingMessageStore.parseReplyConfirmation("haan, 5 minute me")
        )

        assertEquals(ReplyConfirmation.Unclear, IncomingMessageStore.parseReplyConfirmation("hmm maybe"))
        assertEquals(ReplyConfirmation.Unclear, IncomingMessageStore.parseReplyConfirmation("   "))
    }
}
