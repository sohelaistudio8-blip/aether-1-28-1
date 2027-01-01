package com.yasin.assistant.util

import com.yasin.assistant.voice.GeminiLiveProtocol
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 1.28.1: opt-in Gemini Live session resumption contract. */
class Aether1281Test {
    private fun src(path: String): String {
        val candidates = listOf(File(path), File("../$path"))
        return candidates.firstOrNull { it.exists() }?.readText(Charsets.UTF_8) ?: ""
    }

    @Test fun setupOmitsSessionResumptionByDefault() {
        val root = JSONObject(GeminiLiveProtocol.setupMessage("gemini-live-1", "system"))
            .getJSONObject("setup")
        assertFalse(root.has("sessionResumption"))
    }

    @Test fun setupEnablesNewSessionResumptionOnlyWhenRequested() {
        val root = JSONObject(
            GeminiLiveProtocol.setupMessage(
                model = "gemini-live-1",
                systemInstruction = "system",
                sessionResumptionEnabled = true
            )
        ).getJSONObject("setup")
        assertTrue(root.has("sessionResumption"))
        assertEquals(0, root.getJSONObject("sessionResumption").length())
    }

    @Test fun setupSendsOnlyTheLatestOpaqueResumeHandle() {
        val handle = "opaque-provider-handle-123"
        val root = JSONObject(
            GeminiLiveProtocol.setupMessage(
                model = "gemini-live-1",
                systemInstruction = "system",
                sessionResumptionEnabled = true,
                resumptionHandle = handle
            )
        ).getJSONObject("setup")
        assertEquals(handle, root.getJSONObject("sessionResumption").getString("handle"))
    }

    @Test fun parsesCamelCaseSessionCheckpointAndGoAway() {
        val events = GeminiLiveProtocol.parseServer(
            """{"goAway":{"timeLeft":"10s"},"sessionResumptionUpdate":{"newHandle":"h-1","resumable":true,"lastConsumedClientMessageIndex":12}}"""
        )
        assertTrue(events.any { it.kind == GeminiLiveProtocol.Kind.GO_AWAY })
        val checkpoint = events.single { it.kind == GeminiLiveProtocol.Kind.SESSION_RESUMPTION_UPDATE }
        assertEquals("h-1", checkpoint.resumptionHandle)
        assertTrue(checkpoint.resumable)
        assertEquals(12L, checkpoint.lastConsumedClientMessageIndex)
    }

    @Test fun parsesSnakeCaseSessionCheckpoint() {
        val events = GeminiLiveProtocol.parseServer(
            """{"session_resumption_update":{"new_handle":"h-2","resumable":true,"last_consumed_client_message_index":7}}"""
        )
        val checkpoint = events.single { it.kind == GeminiLiveProtocol.Kind.SESSION_RESUMPTION_UPDATE }
        assertEquals("h-2", checkpoint.resumptionHandle)
        assertTrue(checkpoint.resumable)
        assertEquals(7L, checkpoint.lastConsumedClientMessageIndex)
    }

    @Test fun privacyAndRecoveryWiringArePresentAndDefaultOff() {
        val prefs = src("app/src/main/java/com/yasin/assistant/data/Prefs.kt")
        val engine = src("app/src/main/java/com/yasin/assistant/voice/LiveCallEngine.kt")
        val client = src("app/src/main/java/com/yasin/assistant/voice/GeminiLiveClient.kt")
        val worker = src("aether-backend/src/index.js")
        val settings = src("app/src/main/java/com/yasin/assistant/ui/SettingsScreen.kt")
        val privacy = src("PRIVACY.md")

        assertTrue(prefs.contains("getBoolean(\"live_session_resume\", false)"))
        assertTrue(engine.contains("connectUsingLatestSessionHandle"))
        assertTrue(engine.contains("isResumeHandleRejection"))
        assertTrue(engine.contains("failureDetail.contains(\"resumption\")"))
        assertTrue(engine.contains("discarding stale checkpoint; starting a fresh session"))
        assertTrue(client.contains("onSessionResumptionUpdate"))
        assertTrue(client.contains("private var setupReady = false"))
        assertTrue(client.contains("closed || !setupReady"))
        assertTrue(client.contains("setupReady = true"))
        assertTrue(worker.contains("sessionResumption: {}"))
        assertTrue(settings.contains("Live Call session continuity"))
        assertTrue(privacy.contains("Live Call session continuity"))
        assertTrue(privacy.contains("মাইক্রোফোনের অডিও লাইভ প্রসেসিংয়ের জন্য Google-এ"))
    }
}
