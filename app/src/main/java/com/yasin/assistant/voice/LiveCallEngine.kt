package com.yasin.assistant.voice

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.yasin.assistant.util.VoiceKeys
import org.json.JSONArray
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** 1.27.0: blocking fetch of one short-lived Gemini Live token from the AETHER backend. */
fun interface LiveTokenFetcher {
    fun fetch(model: String): LiveTokenBroker.TokenReply
}

/**
 * 1.26.0: the native Gemini Live call engine.
 *
 * It owns the real-time speech-to-speech path:
 *  - continuous microphone stream (PCM16 16 kHz mono) -> Gemini Live WebSocket
 *  - streaming playback of the server's 24 kHz PCM (PcmStreamPlayer), starts with the first chunk
 *  - barge-in: server "interrupted" (or the user tapping interrupt) clears the playback at once
 *  - one turn at a time: audio is only sent when the state machine allows it
 *  - reconnect with exponential backoff + jitter (max 3) when the socket drops
 *  - any dead path (401/403/404, spent quota) is cached and never retried in this session
 *  - when Live cannot work, [Callback.onFallback] lets the app switch to the existing
 *    record -> STT -> LLM -> Gemini TTS / ElevenLabs pipeline without ending the call.
 */
class LiveCallEngine(private val app: Context) {

    interface Callback {
        fun onState(state: VoiceStateMachine.State)
        fun onUserText(text: String)
        fun onAssistantText(text: String)
        fun onToolCall(id: String, name: String, argsJson: String)
        fun onFallback(reason: String)
        fun onDiagnostics(d: LiveVoiceDiagnostics)
        fun onLog(step: String, code: String, detail: String)
    }

    private val stateLock = Any()
    private val micLock = Any()
    private val reconnecting = AtomicBoolean(false)
    private val playbackEpoch = AtomicLong(0L)
    private val playbackDrainId = AtomicLong(0L)
    private val sessionHandleLock = Any()
    @Volatile private var sessionResumptionEnabled = false
    @Volatile private var sessionResumptionHandle = ""
    @Volatile private var state = VoiceStateMachine.State()
    @Volatile private var active = false
    @Volatile private var intentionalClose = false
    @Volatile private var muted = false
    @Volatile private var currentClient: GeminiLiveClient? = null
    @Volatile private var currentKey: String = ""
    @Volatile private var currentTail: String = ""
    @Volatile private var currentModel: String = ""
    @Volatile private var currentPrompt: String = ""
    @Volatile private var currentVoice: String = "Kore"
    @Volatile private var currentTools: JSONArray? = null
    @Volatile private var player: PcmStreamPlayer? = null
    @Volatile private var playbackDrainThread: Thread? = null
    @Volatile private var startThread: Thread? = null
    @Volatile private var micThread: Thread? = null
    @Volatile private var micStop = false
    @Volatile private var connLatch: CountDownLatch? = null
    @Volatile private var connOk = false
    @Volatile private var connErrorCode: String = ""
    @Volatile private var connErrorDetail: String = ""
    @Volatile private var brokerMode = false
    @Volatile private var brokerFetcher: LiveTokenFetcher? = null
    @Volatile private var relayMode = false
    @Volatile private var relayBaseUrl: String = ""
    @Volatile private var relayToken: String = ""
    @Volatile private var diag = LiveVoiceDiagnostics()
    private val inputBuf = StringBuilder()
    private val outputBuf = StringBuilder()

    val isActive: Boolean get() = active
    val currentState: VoiceStateMachine.State get() = state

    fun diagnostics(): LiveVoiceDiagnostics = diag

    /** Start the Live session. Runs in its own background thread; returns at once. */
    @Synchronized
    fun start(
        keys: List<String>,
        systemPrompt: String,
        voiceName: String,
        tools: JSONArray?,
        cb: Callback,
        resumeSession: Boolean = false
    ) {
        if (active) return
        active = true
        intentionalClose = false
        sessionResumptionEnabled = resumeSession
        synchronized(sessionHandleLock) { sessionResumptionHandle = "" }
        inputBuf.setLength(0)
        outputBuf.setLength(0)
        currentPrompt = systemPrompt
        currentVoice = voiceName
        currentTools = tools
        brokerMode = false
        brokerFetcher = null
        relayMode = false
        relayBaseUrl = ""
        relayToken = ""
        reconnecting.set(false)
        setState(VoiceStateMachine.Event.Start, cb)
        startThread = Thread({ runStart(keys, cb) }, "aether-live-start").apply { isDaemon = true; start() }
    }

    /**
     * 1.27.0: start the Live session with short-lived ephemeral tokens from the AETHER backend.
     * No Gemini key is used in the app on this path. Every connect/reconnect asks [fetcher] for a
     * fresh token (each token allows one new session and is short-lived). If the backend or Gemini
     * fails, [Callback.onFallback] lets the app continue with Gemini TTS / ElevenLabs / phone TTS.
     */
    @Synchronized
    fun startWithBroker(
        fetcher: LiveTokenFetcher,
        systemPrompt: String,
        voiceName: String,
        tools: JSONArray?,
        cb: Callback,
        resumeSession: Boolean = false
    ) {
        if (active) return
        active = true
        intentionalClose = false
        sessionResumptionEnabled = resumeSession
        synchronized(sessionHandleLock) { sessionResumptionHandle = "" }
        inputBuf.setLength(0)
        outputBuf.setLength(0)
        currentPrompt = systemPrompt
        currentVoice = voiceName
        currentTools = tools
        brokerMode = true
        brokerFetcher = fetcher
        relayMode = false
        relayBaseUrl = ""
        relayToken = ""
        reconnecting.set(false)
        setState(VoiceStateMachine.Event.Start, cb)
        startThread = Thread({ runStartBroker(cb) }, "aether-live-broker").apply { isDaemon = true; start() }
    }

    /**
     * 1.28.0: start the Live session through the AETHER backend WebSocket relay.
     * The app opens wss://<backend host>/v1/live/ws with its own backend token in the
     * Authorization header. The Worker adds the real Gemini key on the server side and relays
     * frames unchanged. The raw Gemini key is never used in the app on this path. If the relay or
     * Gemini fails, [Callback.onFallback] lets the app continue with Gemini TTS / ElevenLabs /
     * phone TTS exactly as before.
     */
    @Synchronized
    fun startWithRelay(
        baseUrl: String,
        appToken: String,
        systemPrompt: String,
        voiceName: String,
        tools: JSONArray?,
        cb: Callback,
        resumeSession: Boolean = false
    ) {
        if (active) return
        active = true
        intentionalClose = false
        sessionResumptionEnabled = resumeSession
        synchronized(sessionHandleLock) { sessionResumptionHandle = "" }
        inputBuf.setLength(0)
        outputBuf.setLength(0)
        currentPrompt = systemPrompt
        currentVoice = voiceName
        currentTools = tools
        brokerMode = false
        brokerFetcher = null
        relayMode = true
        relayBaseUrl = baseUrl
        relayToken = appToken
        reconnecting.set(false)
        setState(VoiceStateMachine.Event.Start, cb)
        startThread = Thread({ runStartRelay(cb) }, "aether-live-relay").apply { isDaemon = true; start() }
    }

    /** Relay target for one model. Null when the backend URL cannot be used. */
    private fun buildRelay(model: String): GeminiLiveClient.Relay? {
        val t = LiveTokenBroker.relayTarget(relayBaseUrl, model) ?: return null
        return GeminiLiveClient.Relay(t.host, t.port, t.pathAndQuery, t.secure, relayToken)
    }

    /** 1.28.0: relay start path. Tries each verified Live model through the Worker relay. */
    private fun runStartRelay(cb: Callback) {
        var lastReason = ""
        run {
            for (model in GeminiLiveProtocol.MODELS) {
                if (!active) return@run
                val relay = buildRelay(model)
                if (relay == null) {
                    lastReason = "backend url invalid"
                    log(cb, "live_relay", "BAD_URL", "backend relay target could not be built")
                    break
                }
                updateDiag(cb) { it.copy(activeProvider = "Gemini Live", activeModel = model, connection = "connecting", errorCode = "") }
                val err = connectAttempt("", "relay", model, cb, relay = relay)
                if (err == null) {
                    log(cb, "live_connected", "OK", "provider=Gemini Live model=$model route=relay")
                    return@run
                }
                lastReason = err
                log(cb, "live_connect", err, "model=$model route=relay detail=$connErrorDetail")
                if (err == VoiceErrors.QUOTA_EXHAUSTED || err == VoiceErrors.KEY_REJECTED ||
                    err == VoiceErrors.KEY_NOT_ALLOWED || err == VoiceErrors.FORBIDDEN
                ) break
            }
        }
        if (active) fallback(lastReason.ifBlank { "no Live model could connect through the backend relay" }, cb)
    }

    private fun updateDiag(cb: Callback, f: (LiveVoiceDiagnostics) -> LiveVoiceDiagnostics) {
        val d = f(diag)
        diag = d
        try { cb.onDiagnostics(d) } catch (e: Exception) {}
    }

    private fun log(cb: Callback, step: String, code: String, detail: String) {
        try { cb.onLog(step, code, detail) } catch (e: Exception) {}
    }

    private fun setState(e: VoiceStateMachine.Event, cb: Callback) {
        val next = synchronized(stateLock) {
            state = VoiceStateMachine.reduce(state, e)
            state
        }
        try { cb.onState(next) } catch (ex: Exception) {}
    }

    private fun forceState(s: VoiceCallState, cb: Callback, error: String = "") {
        val next = synchronized(stateLock) {
            if (!active && s != VoiceCallState.ENDED) state else {
                state = state.copy(state = s, lastError = if (error.isNotBlank()) error else state.lastError)
                state
            }
        }
        try { cb.onState(next) } catch (ex: Exception) {}
    }

    private fun runStart(keys: List<String>, cb: Callback) {
        var lastReason = ""
        var lastQuota = ""
        run {
            for (key in keys) {
                if (!active) return@run
                if (key.isBlank()) continue
                val tail = VoiceKeys.tail4(key)
                var keyDone = false
                for (model in GeminiLiveProtocol.MODELS) {
                    if (!active || keyDone) break
                    if (DeadPathCache.isDead("gemini_live", tail, model)) {
                        log(cb, "live_model", "SKIP_DEAD_PATH", "model=$model key=…$tail cached=${DeadPathCache.codeOf("gemini_live", tail, model)}")
                        continue
                    }
                    updateDiag(cb) { it.copy(activeProvider = "Gemini Live", activeModel = model, connection = "connecting", errorCode = "") }
                    val err = connectAttempt(key, tail, model, cb)
                    if (err == null) {
                        // Connected: reader thread drives this session from now on.
                        log(cb, "live_connected", "OK", "provider=Gemini Live model=$model key=…$tail")
                        return@run
                    }
                    lastReason = err
                    val dead = VoiceErrors.isDeadPath(err)
                    if (dead) DeadPathCache.mark("gemini_live", tail, model, err)
                    if (err == VoiceErrors.QUOTA_EXHAUSTED) {
                        lastQuota = "HTTP 429 quota exhausted on Gemini Live key=…$tail"
                        updateDiag(cb) { it.copy(quotaError = lastQuota, errorCode = err) }
                    }
                    log(cb, "live_connect", err, "model=$model key=…$tail detail=$connErrorDetail")
                    // A bad key / spent quota / model-not-allowed stops this key for every model.
                    if (err == VoiceErrors.QUOTA_EXHAUSTED || err == VoiceErrors.KEY_REJECTED ||
                        err == VoiceErrors.KEY_NOT_ALLOWED || err == VoiceErrors.FORBIDDEN
                    ) keyDone = true
                }
            }
        }
        if (active) fallback(lastReason.ifBlank { "no Live model could connect" }, cb)
    }

    /** 1.27.0: ephemeral-token start path. Tries each verified Live model with a fresh token. */
    private fun runStartBroker(cb: Callback) {
        var lastReason = ""
        run {
            for (model in GeminiLiveProtocol.MODELS) {
                if (!active) return@run
                updateDiag(cb) { it.copy(activeProvider = "Gemini Live", activeModel = model, connection = "connecting", errorCode = "") }
                val reply = try { brokerFetcher?.fetch(model) } catch (e: Exception) { null }
                if (reply == null || !reply.ok) {
                    val code = reply?.error?.ifBlank { "backend_error" } ?: "backend_error"
                    lastReason = "backend token error: $code"
                    log(cb, "live_token", code, "backend token request failed for model=$model")
                    updateDiag(cb) { it.copy(errorCode = code, failover = "next provider") }
                    // Backend auth/config errors are the same for every model: stop trying.
                    if (code == "unauthorized" || code == "backend_not_configured" || code == "bad_request") return@run
                    continue
                }
                val useModel = reply.model.ifBlank { model }
                updateDiag(cb) { it.copy(activeProvider = "Gemini Live", activeModel = useModel, connection = "connecting", errorCode = "") }
                val err = connectAttempt(reply.token, "eph", useModel, cb, ephemeral = true)
                if (err == null) {
                    log(cb, "live_connected", "OK", "provider=Gemini Live model=$useModel token=ephemeral")
                    return@run
                }
                lastReason = err
                log(cb, "live_connect", err, "model=$useModel token=ephemeral detail=$connErrorDetail")
                if (err == VoiceErrors.QUOTA_EXHAUSTED || err == VoiceErrors.KEY_REJECTED ||
                    err == VoiceErrors.KEY_NOT_ALLOWED || err == VoiceErrors.FORBIDDEN
                ) break
            }
        }
        if (active) fallback(lastReason.ifBlank { "no Live model could connect with a backend token" }, cb)
    }

    /**
     * One connect attempt. Returns null on success (setupComplete received, player and mic
     * started), else the classified error code.
     */
    private fun connectAttempt(
        key: String,
        tail: String,
        model: String,
        cb: Callback,
        ephemeral: Boolean = false,
        relay: GeminiLiveClient.Relay? = null,
        resumeHandle: String = ""
    ): String? {
        connOk = false
        connErrorCode = ""
        connErrorDetail = ""
        val latch = CountDownLatch(1)
        connLatch = latch
        val client = if (relay != null) GeminiLiveClient("", false, relay) else GeminiLiveClient(key, ephemeral)
        currentClient = client
        currentKey = key
        currentTail = tail
        currentModel = model
        val me = client
        val listener = object : GeminiLiveClient.Listener {
            override fun onSetupComplete() {
                if (currentClient !== me) return
                connOk = true
                connLatch?.countDown()
            }
            override fun onAudio(pcm: ByteArray, sampleRate: Int) {
                if (currentClient !== me || !active) return
                if (state.state == VoiceCallState.LISTENING || state.state == VoiceCallState.THINKING || state.state == VoiceCallState.FALLBACK_ACTIVE) {
                    forceState(VoiceCallState.SPEAKING, cb)
                    updateDiag(cb) { it.copy(playback = "streaming") }
                }
                playbackEpoch.incrementAndGet()
                val livePlayer = player
                livePlayer?.enqueue(pcm)
                val playbackError = livePlayer?.lastError.orEmpty().ifBlank {
                    if ((livePlayer?.droppedChunks ?: 0L) > 0L) "QUEUE_OVERFLOW" else ""
                }
                if (playbackError.isNotBlank()) {
                    log(cb, "live_playback", playbackError, "live audio output failed; switching to fallback")
                    fallback("live playback failed: $playbackError", cb)
                }
            }
            override fun onInterrupted() {
                if (currentClient !== me || !active) return
                playbackEpoch.incrementAndGet()
                playbackDrainId.incrementAndGet()
                playbackDrainThread?.interrupt()
                player?.clear()
                setState(VoiceStateMachine.Event.ServerInterrupted, cb)
                updateDiag(cb) { it.copy(playback = "interrupted") }
                log(cb, "live_barge_in", "SERVER_INTERRUPTED", "playback cleared at once")
            }
            override fun onTurnComplete() {
                if (currentClient !== me || !active) return
                val livePlayer = player
                val playbackError = livePlayer?.lastError.orEmpty().ifBlank {
                    if ((livePlayer?.droppedChunks ?: 0L) > 0L) "QUEUE_OVERFLOW" else ""
                }
                if (playbackError.isNotBlank()) {
                    fallback("live playback failed: $playbackError", cb)
                    return
                }
                val drainEpoch = playbackEpoch.get()
                val drainId = playbackDrainId.incrementAndGet()
                livePlayer?.finish()
                // A server turnComplete only means the final PCM was delivered to the app. It
                // does not mean AudioTrack has played it. Wait for the actual playback head to
                // drain before exposing LISTENING or reporting playback=idle.
                playbackDrainThread?.interrupt()
                val waiter = Thread({
                    val drained = livePlayer?.waitIdle(60_000L) ?: true
                    if (currentClient !== me || !active || playbackDrainId.get() != drainId ||
                        playbackEpoch.get() != drainEpoch
                    ) return@Thread
                    val finalError = livePlayer?.lastError.orEmpty().ifBlank {
                        if ((livePlayer?.droppedChunks ?: 0L) > 0L) "QUEUE_OVERFLOW" else ""
                    }
                    if (!drained || finalError.isNotBlank()) {
                        val reason = finalError.ifBlank { "audio_drain_timeout" }
                        log(cb, "live_playback", reason, "audio output did not drain after turn completion")
                        fallback("live playback failed: $reason", cb)
                        return@Thread
                    }
                    if (currentClient !== me || !active || playbackDrainId.get() != drainId ||
                        playbackEpoch.get() != drainEpoch
                    ) return@Thread
                    flushTranscripts(cb)
                    setState(VoiceStateMachine.Event.TurnComplete, cb)
                    updateDiag(cb) { it.copy(playback = "idle") }
                }, "aether-live-drain-$drainId").apply { isDaemon = true }
                playbackDrainThread = waiter
                waiter.start()
            }
            override fun onInputText(text: String) {
                if (currentClient !== me || !active) return
                synchronized(inputBuf) { inputBuf.append(text) }
            }
            override fun onOutputText(text: String) {
                if (currentClient !== me || !active) return
                synchronized(outputBuf) { outputBuf.append(text) }
            }
            override fun onToolCall(id: String, name: String, argsJson: String) {
                if (currentClient !== me || !active) return
                log(cb, "live_tool_call", "OK", "tool=$name")
                try { cb.onToolCall(id, name, argsJson) } catch (e: Exception) {}
            }
            override fun onGoAway() {
                if (currentClient !== me || !active) return
                log(cb, "live_goaway", "GOAWAY", "server asked to reconnect; attempting session resume now")
                // GoAway is an advance warning, so start the replacement connection now instead
                // of waiting for the upstream to close the old WebSocket.
                if (reconnecting.compareAndSet(false, true)) {
                    Thread({
                        try {
                            try { me.close(1000, "server_goaway") } catch (e: Exception) {}
                            reconnectLoop(1000, "server_goaway", cb)
                        } finally {
                            reconnecting.set(false)
                        }
                    }, "aether-live-goaway-resume").apply { isDaemon = true; start() }
                }
            }
            override fun onSessionResumptionUpdate(handle: String, resumable: Boolean) {
                if (currentClient !== me || !active || !sessionResumptionEnabled) return
                synchronized(sessionHandleLock) {
                    sessionResumptionHandle = if (resumable && handle.isNotBlank()) handle else ""
                }
                log(
                    cb,
                    "live_session_resume",
                    if (resumable && handle.isNotBlank()) "HANDLE_UPDATED" else "NOT_RESUMABLE",
                    "server session checkpoint updated"
                )
            }
            override fun onError(code: String, detail: String) {
                if (currentClient !== me) return
                connErrorCode = code
                connErrorDetail = detail
                if (!connOk) connLatch?.countDown()
                updateDiag(cb) { it.copy(errorCode = code, failover = if (VoiceErrors.isDeadPath(code)) "next provider" else "retry") }
                log(cb, "live_error", code, detail)
            }
            override fun onClosed(closeCode: Int, reason: String) {
                if (currentClient !== me) return
                if (!connOk) {
                    if (connErrorCode.isBlank()) {
                        val c = VoiceErrors.fromWsClose(closeCode, reason)
                        connErrorCode = c
                        connErrorDetail = "ws close $closeCode ${reason.take(160)}"
                    }
                    connLatch?.countDown()
                    return
                }
                if (!active || intentionalClose) return
                log(cb, "live_closed", "DISCONNECTED", "ws close $closeCode ${reason.take(120)}")
                if (reconnecting.compareAndSet(false, true)) {
                    try { reconnectLoop(closeCode, reason, cb) } finally { reconnecting.set(false) }
                }
            }
        }
        val fail = me.connect(
            model,
            currentPrompt,
            currentVoice,
            currentTools,
            listener,
            sessionResumptionEnabled = sessionResumptionEnabled,
            resumptionHandle = resumeHandle
        )
        if (fail != null) {
            connErrorCode = fail.code
            connErrorDetail = fail.detail
            try { me.close() } catch (e: Exception) {}
            if (currentClient === me) currentClient = null
            return fail.code
        }
        val ok = try { latch.await(12, TimeUnit.SECONDS) } catch (e: InterruptedException) { false }
        if (!active) { try { me.close() } catch (e: Exception) {}; return VoiceErrors.NETWORK }
        if (ok && connOk) {
            // Player: starts on first audio chunk. Mic: continuous 16 kHz stream.
            val p = player ?: PcmStreamPlayer(GeminiLiveProtocol.AUDIO_OUT_RATE).also { player = it }
            p.start(app)
            updateDiag(cb) {
                it.copy(
                    activeProvider = "Gemini Live",
                    activeModel = model,
                    connection = "connected",
                    playback = "ready",
                    errorCode = "",
                    reconnectAttempts = 0
                )
            }
            setState(VoiceStateMachine.Event.Connected(model), cb)
            startMic(cb)
            return null
        }
        val code = connErrorCode.ifBlank { if (!ok) VoiceErrors.TIMEOUT else VoiceErrors.NETWORK }
        if (connErrorDetail.isBlank()) connErrorDetail = if (!ok) "setup timeout (12 s)" else ""
        try { me.close() } catch (e: Exception) {}
        if (currentClient === me) currentClient = null
        return code
    }

    private fun flushTranscripts(cb: Callback) {
        val user = synchronized(inputBuf) { inputBuf.toString().trim().also { inputBuf.setLength(0) } }
        val bot = synchronized(outputBuf) { outputBuf.toString().trim().also { outputBuf.setLength(0) } }
        if (user.isNotEmpty()) try { cb.onUserText(user) } catch (e: Exception) {}
        if (bot.isNotEmpty()) {
            try { cb.onAssistantText(bot) } catch (e: Exception) {}
            updateDiag(cb) { it.copy(lastSuccessfulResponse = bot.replace(Regex("\\s+"), " ").take(120)) }
        }
    }

    /**
     * Reconnect with the latest provider checkpoint. If the handle expired or was rejected,
     * discard it and immediately start a fresh Live context rather than retrying a dead handle.
     */
    private fun connectUsingLatestSessionHandle(cb: Callback): String? {
        val handle = if (sessionResumptionEnabled) synchronized(sessionHandleLock) { sessionResumptionHandle } else ""
        fun connect(resumeHandle: String): String? {
            if (relayMode) {
                val relay = buildRelay(currentModel) ?: return "bad_request"
                return connectAttempt("", "relay", currentModel, cb, relay = relay, resumeHandle = resumeHandle)
            }
            if (brokerMode) {
                // Each reconnect needs a fresh one-use ephemeral token. The Worker must authorize
                // sessionResumption in the token constraints for handle-based recovery to work.
                val reply = try { brokerFetcher?.fetch(currentModel) } catch (e: Exception) { null }
                if (reply == null || !reply.ok) {
                    val code = reply?.error?.ifBlank { "backend_error" } ?: "backend_error"
                    log(cb, "live_token", code, "reconnect token request failed")
                    return code
                }
                return connectAttempt(
                    reply.token, "eph", reply.model.ifBlank { currentModel }, cb,
                    ephemeral = true, resumeHandle = resumeHandle
                )
            }
            return connectAttempt(currentKey, currentTail, currentModel, cb, resumeHandle = resumeHandle)
        }

        val first = connect(handle)
        if (first == null || handle.isBlank() || !sessionResumptionEnabled || !active) return first

        // Do not burn a second session/token for unrelated failures such as 429, network loss,
        // authentication failure or a bad model. Only a provider response that explicitly
        // identifies the resume/session handle as invalid justifies a fresh-session retry.
        val failureDetail = connErrorDetail.lowercase()
        val isResumeHandleRejection = first == "bad_request" &&
            (failureDetail.contains("session") || failureDetail.contains("resumption") || failureDetail.contains("handle"))
        if (!isResumeHandleRejection) return first

        synchronized(sessionHandleLock) {
            if (sessionResumptionHandle == handle) sessionResumptionHandle = ""
        }
        log(cb, "live_session_resume", "HANDLE_REJECTED", "discarding stale checkpoint; starting a fresh session")
        return connect("")
    }

    private fun reconnectLoop(closeCode: Int, reason: String, cb: Callback) {
        var lastErr = VoiceErrors.fromWsClose(closeCode, reason)
        for (attempt in 1..VoiceStateMachine.MAX_RECONNECT) {
            if (!active) return
            setState(VoiceStateMachine.Event.ReconnectScheduled(attempt), cb)
            updateDiag(cb) {
                it.copy(connection = "reconnecting", reconnectAttempts = attempt, errorCode = lastErr)
            }
            log(cb, "live_reconnect", "ATTEMPT_$attempt", "after close $closeCode $lastErr")
            val delay = VoiceStateMachine.backoffMs(attempt - 1, Math.random())
            try { Thread.sleep(delay) } catch (e: InterruptedException) { return }
            if (!active) return
            if (!brokerMode && DeadPathCache.isDead("gemini_live", currentTail, currentModel)) break
            val err: String?
            err = connectUsingLatestSessionHandle(cb)
            if (err == "backend_not_configured" || err == "unauthorized" || err == "bad_request") break
            if (err == "backend_error" || err == "rate_limited") {
                lastErr = err
                continue
            }
            if (err == null) {
                setState(VoiceStateMachine.Event.Reconnected, cb)
                val route = if (relayMode) "relay" else if (brokerMode) "ephemeral" else "key"
                log(cb, "live_reconnect", "OK", "attempt=$attempt model=$currentModel route=$route")
                return
            }
            lastErr = err
            if (VoiceErrors.isDeadPath(err)) {
                if (!brokerMode) DeadPathCache.mark("gemini_live", currentTail, currentModel, err)
                break
            }
        }
        if (active) fallback("reconnect failed: $lastErr", cb)
    }

    private fun fallback(reason: String, cb: Callback) {
        if (!active) return
        active = false
        intentionalClose = true
        synchronized(sessionHandleLock) { sessionResumptionHandle = "" }
        stopAudio()
        try { currentClient?.close(1000, "fallback") } catch (e: Exception) {}
        currentClient = null
        setState(VoiceStateMachine.Event.Fallback(reason, "Gemini Live", "Gemini TTS / ElevenLabs"), cb)
        updateDiag(cb) {
            it.copy(connection = "closed", microphone = "idle", playback = "idle", errorCode = reason)
        }
        log(cb, "live_fallback", "FALLBACK", reason)
        try { cb.onFallback(reason) } catch (e: Exception) {}
    }

    private fun startMic(cb: Callback) {
        synchronized(micLock) {
            val existing = micThread
            if (existing?.isAlive == true) return
            micThread = null
            micStop = false
            lateinit var worker: Thread
            worker = Thread({
                val failure = captureMic(cb)
                synchronized(micLock) {
                    if (micThread === Thread.currentThread()) micThread = null
                }
                // Recover only after AudioRecord has been released and the worker reference cleared.
                if (failure != null && active && !micStop) fallback(failure, cb)
            }, "aether-live-mic").apply { isDaemon = true }
            micThread = worker
            worker.start()
        }
    }

    /** Owns AudioRecord from construction through release and returns a classified failure. */
    private fun captureMic(cb: Callback): String? {
        val granted = try {
            ContextCompat.checkSelfPermission(app, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        } catch (e: Exception) { false }
        if (!granted) {
            log(cb, "live_mic", "PERMISSION_DENIED", "RECORD_AUDIO not granted")
            updateDiag(cb) { it.copy(microphone = "permission_denied") }
            return "mic_permission"
        }

        val rate = GeminiLiveProtocol.AUDIO_IN_RATE
        var recorder: AudioRecord? = null
        val sources = listOf(MediaRecorder.AudioSource.MIC, MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        for (source in sources) {
            var candidate: AudioRecord? = null
            try {
                val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                if (min == AudioRecord.ERROR || min == AudioRecord.ERROR_BAD_VALUE) continue
                val bufferBytes = maxOf(min, 6400)
                candidate = AudioRecord.Builder()
                    .setAudioSource(source)
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(rate)
                            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(bufferBytes * 2)
                    .build()
                if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                    recorder = candidate
                    break
                }
                try { candidate.release() } catch (e: Exception) {}
            } catch (e: Exception) {
                try { candidate?.release() } catch (ignored: Exception) {}
            }
        }

        val record = recorder ?: run {
            log(cb, "live_mic", "INIT_FAILED", "no AudioRecord source could be initialized")
            updateDiag(cb) { it.copy(microphone = "init_failed") }
            return "mic_init_failed"
        }
        var failure: String? = null
        var bytesSent = 0L
        val startedAt = System.currentTimeMillis()
        try {
            record.startRecording()
            if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                log(cb, "live_mic", "START_FAILED", "recordingState=${record.recordingState}")
                failure = "mic_start_failed"
            } else {
                updateDiag(cb) { it.copy(microphone = "streaming") }
                log(cb, "live_mic", "OK", "source=${if (record.audioSource == MediaRecorder.AudioSource.MIC) "MIC" else "VOICE_COMMUNICATION"} sr=$rate")
                val chunk = ByteArray(1280) // 40 ms PCM16, 16 kHz, mono.
                while (active && !micStop) {
                    val count = try {
                        record.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                    } catch (e: Exception) {
                        log(cb, "live_mic", "READ_EXCEPTION", e.javaClass.simpleName)
                        -1
                    }
                    if (count < 0) {
                        failure = when (count) {
                            AudioRecord.ERROR_DEAD_OBJECT -> "mic_dead_object"
                            AudioRecord.ERROR_INVALID_OPERATION -> "mic_invalid_operation"
                            AudioRecord.ERROR_BAD_VALUE -> "mic_bad_value"
                            else -> "mic_read_failed"
                        }
                        log(cb, "live_mic", failure.uppercase(), "AudioRecord.read returned $count")
                        break
                    }
                    if (count == 0) {
                        try { Thread.sleep(5L) } catch (e: InterruptedException) { break }
                        continue
                    }
                    if (!muted && VoiceStateMachine.shouldSendAudio(state.state)) {
                        val frame = if (count == chunk.size) chunk.copyOf() else chunk.copyOf(count)
                        if (currentClient?.sendAudio(frame) == true) bytesSent += count
                    }
                }
            }
        } catch (e: Exception) {
            if (active && !micStop) {
                failure = "mic_runtime_error"
                log(cb, "live_mic", "ERROR", "${e.javaClass.simpleName}: ${(e.message ?: "").take(100)}")
            }
        } finally {
            try { if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop() } catch (e: Exception) {}
            try { record.release() } catch (e: Exception) {}
            updateDiag(cb) { it.copy(microphone = "idle") }
            val elapsed = (System.currentTimeMillis() - startedAt).coerceAtLeast(1)
            log(cb, "live_mic", "END", "sentBytes=$bytesSent ms=$elapsed")
        }
        return failure
    }

    private fun stopAudio() {
        muted = false // a mute must never silently carry into the next call
        playbackDrainId.incrementAndGet()
        playbackEpoch.incrementAndGet()
        val drain = playbackDrainThread
        playbackDrainThread = null
        try { drain?.interrupt() } catch (e: Exception) {}
        val mic = synchronized(micLock) {
            micStop = true
            micThread
        }
        try { mic?.interrupt() } catch (e: Exception) {}
        if (mic != null && mic !== Thread.currentThread()) {
            try { mic.join(1_200L) } catch (e: InterruptedException) { Thread.currentThread().interrupt() }
        }
        synchronized(micLock) {
            if (micThread === mic && mic?.isAlive != true) micThread = null
        }
        try { player?.release() } catch (e: Exception) {}
        player = null
    }

    /** Ask the model to speak a line in its native voice (for example the call greeting). */
    fun sendTextTurn(text: String): Boolean = currentClient?.sendText(text) ?: false

    /** Return the result of a tool call so the model can continue its spoken answer. */
    fun sendToolResponse(id: String, name: String, result: String): Boolean =
        currentClient?.sendToolResponse(listOf(Triple(id, name, result))) ?: false

    fun setMuted(mute: Boolean) { muted = mute }

    /** Tap-to-interrupt: clear the buffered audio now. */
    fun interrupt() {
        playbackEpoch.incrementAndGet()
        playbackDrainId.incrementAndGet()
        try { playbackDrainThread?.interrupt() } catch (e: Exception) {}
        player?.clear()
        try { currentClient?.sendAudioStreamEnd() } catch (e: Exception) {}
    }

    /** End the call: release microphone, player and socket. */
    @Synchronized
    fun stop(cb: Callback? = null) {
        active = false
        intentionalClose = true
        synchronized(sessionHandleLock) { sessionResumptionHandle = "" }
        sessionResumptionEnabled = false
        brokerMode = false
        brokerFetcher = null
        relayMode = false
        relayBaseUrl = ""
        relayToken = ""
        stopAudio()
        try { currentClient?.close(1000, "call ended") } catch (e: Exception) {}
        currentClient = null
        synchronized(inputBuf) { inputBuf.setLength(0) }
        synchronized(outputBuf) { outputBuf.setLength(0) }
        val next = synchronized(stateLock) {
            state = VoiceStateMachine.reduce(state, VoiceStateMachine.Event.Stop)
            state
        }
        cb?.let {
            try { it.onState(next) } catch (e: Exception) {}
            updateDiag(it) { d -> d.copy(connection = "closed", microphone = "idle", playback = "idle") }
        }
    }
}
