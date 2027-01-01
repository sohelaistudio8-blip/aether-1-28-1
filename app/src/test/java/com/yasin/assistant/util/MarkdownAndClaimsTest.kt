package com.yasin.assistant.util

import com.yasin.assistant.core.Claims
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.17: play/song routing, markdown strip, no fake success claims. */
class PlayRoutingTest {

    private fun titles(t: String): List<String> = IntentRouter.classify(t).filter { it.kind == IntentRouter.Kind.PLAY }.map { it.target }
    private fun plays(t: String): Int = IntentRouter.classify(t).count { it.kind == IntentRouter.Kind.PLAY }

    @Test
    fun banglishPlayCommandsRouteToPlay() {
        assertEquals(listOf("mithya chilo mithya"), titles("mithya chilo mithya song charo"))
        assertEquals(listOf("Shape of You"), titles("Shape of You play koro"))
        assertEquals(listOf("Kesariya"), titles("youtube e Kesariya bajao"))
        assertTrue(plays("song YouTube e charo") == 1)
        assertEquals(listOf(""), titles("gan chalao"))
        assertTrue(plays("play") == 1)
    }

    @Test
    fun banglaPlayCommandsRouteToPlay() {
        assertEquals(listOf("তুমি একা"), titles("ইউটিউবে তুমি একা গানটা চালাও"))
        assertTrue(plays("গানটা বাজাও") == 1)
        assertTrue(plays("শোনাও একটা গান") == 1)
    }

    @Test
    fun sendAndCallAreNeverPlay() {
        assertEquals(0, plays("Badsha ke song pathao"))
        assertEquals(0, plays("song ta WhatsApp e pathao"))
        assertTrue(IntentRouter.classify("Badsha ke msg dao").any { it.kind == IntentRouter.Kind.SEND })
        assertTrue(IntentRouter.classify("Badsha ke call dao").any { it.kind == IntentRouter.Kind.CALL })
        assertTrue(plays("ami aj shundor ekta gan shunlam") == 0)
    }

    @Test
    fun fillerWordsAreNotPartOfTheNameOrBody() {
        val tasks = IntentRouter.classify("achaa wp teh Badsha ke msg dao ami aschi")
        assertEquals(1, tasks.size)
        assertEquals(IntentRouter.Kind.SEND, tasks[0].kind)
        assertEquals("WhatsApp", tasks[0].app)
        assertEquals("Badsha", tasks[0].target)
        assertEquals("ami aschi", tasks[0].message)
        val t2 = IntentRouter.classify("oi sun dekho Badsha M ke likhe pathao ami aschi")
        assertEquals(1, t2.size)
        assertEquals("Badsha M", t2[0].target)
        assertEquals("ami aschi", t2[0].message)
    }

    @Test
    fun quotedTitleWins() {
        assertEquals(listOf("Tumi Robe Nirobe"), titles("play \"Tumi Robe Nirobe\" on youtube"))
    }

    @Test
    fun markdownIsStripped() {
        val inText = "## শিরোনাম\n**গুরুত্বপূর্ণ** কথা\n- প্রথম\n- দ্বিতীয়\n`code` আর __bold__"
        val out = Markdown.strip(inText)
        assertFalse(out.contains("**"))
        assertFalse(out.contains("##"))
        assertFalse(out.contains("`"))
        assertTrue(out.contains("গুরুত্বপূর্ণ কথা"))
        assertTrue(out.contains("• প্রথম"))
        assertTrue(out.contains("code আর bold"))
    }

    @Test
    fun fakePlayClaimIsBlockedWithoutVerifiedTool() {
        assertTrue(Claims.claimsPlayed("গানটা চালিয়ে দিয়েছি, বাজছে"))
        assertTrue(Claims.claimsPlayed("Now playing: Kesariya"))
        assertFalse(Claims.claimsPlayed("গানটা চালানো হয়নি, বাজছে না"))
        val guarded = Claims.guard("গানটা চালিয়ে দিয়েছি, বাজছে!", emptySet(), true)
        assertFalse(guarded.contains("বাজছে!"))
        assertTrue(guarded.contains("যাচাই"))
        // With real verification the reply goes through unchanged.
        assertEquals("গানটা চালিয়ে দিয়েছি, বাজছে!", Claims.guard("গানটা চালিয়ে দিয়েছি, বাজছে!", setOf("play"), true))
    }

    @Test
    fun verifiedTagsReadToolResult() {
        val tags = Claims.verifiedTags("phone_control", "YouTube ALL DONE\nplay: done (verified: Pause control is visible)\nlike: done (verified: the button is now Liked)")
        assertTrue("play" in tags && "like" in tags)
        val bad = Claims.verifiedTags("phone_control", "YouTube task FAILED at: play. The video did not start")
        assertFalse("play" in bad)
    }

    @Test
    fun fakeSentClaimIsBlocked() {
        assertTrue(Claims.claimsSent("Badsha কে মেসেজ পাঠিয়ে দিয়েছি"))
        assertFalse(Claims.claimsSent("মেসেজ পাঠানো যায়নি"))
        val g = Claims.guard("Badsha কে মেসেজ পাঠিয়ে দিয়েছি", emptySet(), true)
        assertTrue(g.contains("যাচাই"))
    }

    @Test
    fun verifiedEvidenceIsBoundToTheCorrectAction() {
        val play = Claims.verifiedTags("phone_control", "play: done (verified: Pause control is visible)")
        assertTrue("play" in play)
        assertFalse("send" in play)
        assertFalse("call" in play)

        val like = Claims.verifiedTags("phone_control", "like: done (verified: the button is now Liked)")
        assertTrue("like" in like)
        assertFalse("send" in like)

        val sent = Claims.verifiedTags("universal_message", "Message sent to 'Badsha' on WhatsApp (verified: a new message bubble appeared in the thread).")
        assertTrue("send" in sent)
        assertFalse("send" in Claims.verifiedTags("send_message", "Message sent to Badsha."))
        assertFalse("send" in Claims.verifiedTags("send_message", "Error: no send button. Screen: play: done (verified: playing)"))

        val call = "Call started to 'Badsha' on WhatsApp (verified: the call screen shows Calling/Ringing)."
        assertTrue("call" in Claims.verifiedTags("routed_call", call))
        assertFalse("call" in Claims.verifiedTags("make_call", "Calling Badsha."))
    }


    @Test
    fun verifiedSocialProofCannotBeBorrowedFromAnUnrelatedToolAndAlarmPhrasesAreGuarded() {
        val fake = "play: done (verified: Pause control is visible)"
        assertFalse("screen output from a read tool must not authorize a play claim", "play" in Claims.verifiedTags("read_screen", fake))
        assertTrue("the phone control route may authorize its own exact proof", "play" in Claims.verifiedTags("phone_control", fake))
        assertTrue(Claims.claimsAlarmSet("I set an alarm for 7 AM."))
        assertTrue(Claims.claimsAlarmSet("অ্যালার্ম সেট করেছি"))
        assertFalse(Claims.claimsAlarmSet("The alarm was not set."))
    }

    @Test
    fun unverifiedCallAndAlarmClaimsAreGuarded() {
        assertTrue(Claims.claimsCalled("Calling Badsha now."))
        assertTrue(Claims.claimsAlarmSet("Alarm has been set for 7 AM."))
        assertFalse(Claims.claimsAlarmSet("The alarm was not set."))
        assertTrue(Claims.guard("Calling Badsha now.", emptySet(), false).contains("not verified"))
        assertTrue(Claims.guard("Alarm has been set for 7 AM.", emptySet(), false).contains("did not confirm"))
    }
}
