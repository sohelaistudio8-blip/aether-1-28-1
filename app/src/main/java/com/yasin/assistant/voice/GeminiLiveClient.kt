package com.yasin.assistant.voice

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.security.SecureRandom
import java.security.MessageDigest
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Base64
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * 1.26.0: Gemini Live API WebSocket client. Minimal RFC 6455 client over TLS (SSLSocket), no new
 * Android dependency. Uses [GeminiLiveProtocol] for JSON and [WsFrame] for framing.
 *
 * What it does:
 * - opens wss://generativelanguage.googleapis.com/ws/...BidiGenerateContent?key=... (or, when
 *   a relay config is given, the AETHER backend relay WebSocket with the app token header;
 *   the real Gemini key then stays on the server)
 * - sends the setup message, waits for setupComplete
 * - streams microphone PCM to the server and delivers 24 kHz PCM audio from the server
 * - reports interrupted/turnComplete/transcripts/tool calls
 * - classifies handshake and server errors with [VoiceErrors] (429 quota vs rate limit, 404 model,
 *   401/403 key) so the caller does not retry a dead path
 */
class GeminiLiveClient(
    private val key: String,
    private val ephemeral: Boolean = false,
    private val relay: Relay? = null
) {

    /** 1.28.0: target of the AETHER backend WebSocket relay. App token goes in a header, never a log. */
    data class Relay(
        val host: String,
        val port: Int,
        val pathAndQuery: String,
        val secure: Boolean,
        val appToken: String
    )

    /** True when [key] is a short-lived ephemeral token from the AETHER backend (not a raw API key). */
    val usesEphemeralToken: Boolean get() = ephemeral

    interface Listener {
        fun onSetupComplete()
        fun onAudio(pcm: ByteArray, sampleRate: Int)
        fun onInterrupted()
        fun onTurnComplete()
        fun onInputText(text: String)
        fun onOutputText(text: String)
        fun onToolCall(id: String, name: String, argsJson: String)
        fun onGoAway()
        fun onSessionResumptionUpdate(handle: String, resumable: Boolean)
        /** Real classified error code (VoiceErrors.*) and a short detail without secrets. */
        fun onError(code: String, detail: String)
        fun onClosed(closeCode: Int, reason: String)
    }

    data class ConnectFailure(val code: String, val http: Int, val detail: String)

    @Volatile private var sock: java.net.Socket? = null
    @Volatile private var input: InputStream? = null
    @Volatile private var output: OutputStream? = null
    private val writeLock = Any()
    private val random = SecureRandom()
    @Volatile private var closed = false
    // Do not send realtimeInput/clientContent/toolResponse until the server confirms setup.
    // The microphone thread survives reconnects, so this gate prevents frames racing ahead of
    // setupComplete on a newly-created socket.
    @Volatile private var setupReady = false
    @Volatile var model: String = ""
        private set
    @Volatile var closeCode: Int = 0
        private set

    /**
     * Synchronous handshake + setup send. Returns null when the WebSocket is open and setup was
     * sent (the server still answers with setupComplete through [Listener]), or the real failure.
     */
    fun connect(
        model: String,
        systemPrompt: String,
        voiceName: String,
        tools: org.json.JSONArray?,
        listener: Listener,
        sessionResumptionEnabled: Boolean = false,
        resumptionHandle: String = ""
    ): ConnectFailure? {
        this.model = model
        if (relay == null && key.isBlank()) return ConnectFailure(VoiceErrors.KEY_REJECTED, 0, "no key")
        var s: java.net.Socket? = null
        try {
            val host = relay?.host ?: GeminiLiveProtocol.HOST
            val port = relay?.port ?: 443
            val secure = relay?.secure ?: true
            val raw: java.net.Socket
            if (secure) {
                val ssl = SSLSocketFactory.getDefault().createSocket() as SSLSocket
                s = ssl // Keep ownership visible to catch/stop cleanup even if TLS setup fails.
                ssl.connect(InetSocketAddress(host, port), 9000)
                // TLS handshake is network I/O too; never leave it without a timeout.
                ssl.soTimeout = 9000
                val params = ssl.sslParameters
                params.endpointIdentificationAlgorithm = "HTTPS"
                try { params.serverNames = listOf(SNIHostName(host)) } catch (e: Exception) {}
                ssl.sslParameters = params
                ssl.startHandshake()
                ssl.soTimeout = 12_000
                raw = ssl
            } else {
                val plain = java.net.Socket()
                s = plain
                plain.connect(InetSocketAddress(host, port), 9000)
                plain.soTimeout = 12_000
                raw = plain
            }
            s = raw
            if (closed) {
                try { raw.close() } catch (e: Exception) {}
                return ConnectFailure(VoiceErrors.NETWORK, 0, "connection cancelled")
            }
            raw.keepAlive = true
            val inp = BufferedInputStream(raw.getInputStream())
            val out = raw.getOutputStream()
            val wsKey = Base64.getEncoder().encodeToString(ByteArray(16).also { random.nextBytes(it) })
            val pathQuery = when {
                relay != null -> relay.pathAndQuery
                ephemeral -> GeminiLiveProtocol.wsUrlForToken(key).removePrefix("wss://${GeminiLiveProtocol.HOST}")
                else -> GeminiLiveProtocol.wsUrl(key).removePrefix("wss://${GeminiLiveProtocol.HOST}")
            }
            val hostHeader = if (relay != null && ((secure && port != 443) || (!secure && port != 80))) "$host:$port" else host
            val origin = if (relay != null) (if (secure) "https://$host" else "http://$host") else GeminiLiveProtocol.WS_ORIGIN
            val authLine = if (relay != null) "Authorization: Bearer ${relay.appToken}\r\n" else ""
            val req = "GET $pathQuery HTTP/1.1\r\n" +
                "Host: $hostHeader\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Key: $wsKey\r\n" +
                "Sec-WebSocket-Version: 13\r\n" +
                "Origin: $origin\r\n" +
                authLine +
                "User-Agent: AETHER/1.28.1\r\n\r\n"
            out.write(req.toByteArray(Charsets.US_ASCII))
            out.flush()
            val head = readHttpHead(inp)
            if (head == null) {
                try { raw.close() } catch (e: Exception) {}
                return ConnectFailure(VoiceErrors.NETWORK, 0, "connection closed during handshake")
            }
            if (closed) {
                try { raw.close() } catch (e: Exception) {}
                return ConnectFailure(VoiceErrors.NETWORK, 0, "connection cancelled")
            }
            val status = head.lineSequence().firstOrNull()?.trim()?.split(" ")?.getOrNull(1)?.toIntOrNull() ?: 0
            if (status != 101) {
                val retryAfter = headerValue(head, "retry-after").let { VoiceErrors.parseRetryAfter(it) }
                val body = try {
                    val buf = ByteArray(900)
                    raw.soTimeout = 1200
                    val n = try { inp.read(buf) } catch (e: Exception) { -1 }
                    if (n > 0) String(buf, 0, n, Charsets.UTF_8) else ""
                } catch (e: Exception) { "" }
                try { raw.close() } catch (e: Exception) {}
                val c = VoiceErrors.classifyHttp("gemini_live", status, body, retryAfter)
                val detail = "HTTP $status " + sanitizeDetail(body).replace(Regex("\\s+"), " ").trim().take(240)
                return ConnectFailure(c.code.ifBlank { VoiceErrors.NETWORK }, status, detail)
            }
            val accept = headerValue(head, "sec-websocket-accept")
            val connectionTokens = headerValue(head, "connection").orEmpty().split(',').map { it.trim().lowercase() }
            val upgrade = headerValue(head, "upgrade").orEmpty().trim()
            val expectedAccept = Base64.getEncoder().encodeToString(
                MessageDigest.getInstance("SHA-1").digest((wsKey + WEBSOCKET_GUID).toByteArray(Charsets.US_ASCII))
            )
            if (!upgrade.equals("websocket", true) || "upgrade" !in connectionTokens || accept != expectedAccept) {
                try { raw.close() } catch (e: Exception) {}
                return ConnectFailure(VoiceErrors.NETWORK, 101, "invalid websocket upgrade response")
            }
            raw.soTimeout = 0
            if (closed) {
                try { raw.close() } catch (e: Exception) {}
                return ConnectFailure(VoiceErrors.NETWORK, 0, "connection cancelled")
            }
            sock = raw
            input = inp
            output = out
            val setup = GeminiLiveProtocol.setupMessage(
                model = model,
                systemInstruction = systemPrompt,
                voiceName = voiceName,
                toolDeclarations = GeminiLiveProtocol.functionDeclarations(tools),
                sessionResumptionEnabled = sessionResumptionEnabled,
                resumptionHandle = resumptionHandle
            )
            if (!sendTextInternal(setup)) {
                close()
                return ConnectFailure(VoiceErrors.NETWORK, 0, "failed to send Gemini Live setup frame")
            }
            if (closed) return ConnectFailure(VoiceErrors.NETWORK, 0, "connection cancelled")
            Thread({ readLoop(listener) }, "aether-live-reader").apply { isDaemon = true; start() }
            return null
        } catch (e: java.net.SocketTimeoutException) {
            try { s?.close() } catch (x: Exception) {}
            return ConnectFailure(VoiceErrors.TIMEOUT, 0, "handshake timeout")
        } catch (e: Exception) {
            try { s?.close() } catch (x: Exception) {}
            return ConnectFailure(VoiceErrors.NETWORK, 0, sanitizeDetail(e.message ?: e.javaClass.simpleName).take(160))
        }
    }

    private fun headerValue(head: String, name: String): String? =
        head.lineSequence().firstOrNull { it.trim().lowercase().startsWith("$name:") }
            ?.substringAfter(":")?.trim()

    /** Never expose API, ephemeral or backend bearer material through diagnostics or callbacks. */
    private fun sanitizeDetail(value: String): String {
        var safe = value
        for (secret in listOf(key, relay?.appToken.orEmpty())) {
            if (secret.length >= 4) safe = safe.replace(secret, "[redacted]")
        }
        return safe.replace(Regex("Bearer\\s+[^\\s,;]+", RegexOption.IGNORE_CASE), "Bearer [redacted]")
            .replace(Regex("AIza[0-9A-Za-z_-]{20,}"), "[redacted]")
    }

    private fun readHttpHead(inp: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var last4 = 0
        while (buf.size() < 8192) {
            val b = inp.read()
            if (b < 0) return null
            buf.write(b)
            last4 = ((last4 shl 8) or b) and 0xFFFFFFFF.toInt()
            if (last4 == 0x0D0A0D0A) return String(buf.toByteArray(), Charsets.US_ASCII)
        }
        return null
    }

    private fun sendTextInternal(text: String): Boolean {
        if (closed) return false
        val out = output ?: return false
        return try {
            synchronized(writeLock) {
                if (closed) return@synchronized false
                val mask = ByteArray(4).also { random.nextBytes(it) }
                out.write(WsFrame.encodeClient(WsFrame.OP_TEXT, text.toByteArray(Charsets.UTF_8), mask))
                out.flush()
                true
            }
        } catch (e: Exception) { false }
    }

    /** Send one microphone chunk (PCM16 16 kHz mono). */
    fun sendAudio(pcm: ByteArray): Boolean {
        if (pcm.isEmpty() || pcm.size > MAX_AUDIO_INPUT_BYTES || closed || !setupReady) return false
        return sendTextInternal(GeminiLiveProtocol.audioMessage(pcm))
    }

    fun sendAudioStreamEnd() {
        if (!closed && setupReady) sendTextInternal(GeminiLiveProtocol.audioStreamEndMessage())
    }

    fun sendText(text: String): Boolean =
        if (closed || !setupReady) false else sendTextInternal(GeminiLiveProtocol.clientTextMessage(text))

    fun sendToolResponse(calls: List<Triple<String, String, String>>): Boolean =
        if (closed || !setupReady) false else sendTextInternal(GeminiLiveProtocol.toolResponseMessage(calls))

    /** Close the socket and stop the reader. Safe to call more than once. */
    fun close(code: Int = 1000, reason: String = "bye") {
        if (closed) return
        closed = true
        try {
            val out = output
            if (out != null) synchronized(writeLock) {
                val mask = ByteArray(4).also { random.nextBytes(it) }
                out.write(WsFrame.encodeClient(WsFrame.OP_CLOSE, WsFrame.closePayload(code, reason), mask))
                out.flush()
            }
        } catch (e: Exception) {}
        setupReady = false
        try { sock?.close() } catch (e: Exception) {}
    }

    private fun readLoop(listener: Listener) {
        val inp = input
        if (inp == null) { listener.onClosed(0, "no input"); return }
        val frag = ByteArrayOutputStream()
        var fragOpcode = -1
        while (!closed) {
            val frame: WsFrame.Frame = try {
                readFrame(inp) ?: break
            } catch (e: Exception) {
                if (!closed) listener.onError(VoiceErrors.NETWORK, "websocket frame read failed (${e.javaClass.simpleName})")
                break
            }
            try {
            when (frame.opcode) {
                WsFrame.OP_PING -> {
                    try {
                        val out = output
                        if (out != null) synchronized(writeLock) {
                            val mask = ByteArray(4).also { random.nextBytes(it) }
                            out.write(WsFrame.encodeClient(WsFrame.OP_PONG, frame.payload, mask))
                            out.flush()
                        }
                    } catch (e: Exception) {}
                }
                WsFrame.OP_PONG -> {}
                WsFrame.OP_CLOSE -> {
                    val (code, reason) = WsFrame.parseClose(frame.payload)
                    closeCode = code
                    val wasClosed = closed
                    if (!wasClosed) close(if (code in 1000..4999 && code !in setOf(1004, 1005, 1006, 1015)) code else 1000, reason)
                    else {
                        closed = true
                        try { sock?.close() } catch (e: Exception) {}
                    }
                    if (!wasClosed) listener.onClosed(code, sanitizeDetail(reason))
                    return
                }
                WsFrame.OP_TEXT, WsFrame.OP_BINARY, WsFrame.OP_CONT -> {
                    if (frame.opcode == WsFrame.OP_BINARY) throw java.io.IOException("unexpected binary frame for JSON Live protocol")
                    val isCont = frame.opcode == WsFrame.OP_CONT
                    if (isCont) {
                        if (fragOpcode < 0) throw java.io.IOException("unexpected continuation frame")
                        if (frag.size().toLong() + frame.payload.size > MAX_MESSAGE_BYTES) {
                            throw java.io.IOException("fragmented websocket message too large")
                        }
                        frag.write(frame.payload)
                        if (frame.fin) {
                            val full = frag.toByteArray()
                            val opcode = fragOpcode
                            frag.reset(); fragOpcode = -1
                            if (opcode == WsFrame.OP_TEXT) {
                                val text = decodeUtf8(full)
                                if (text.isNotBlank()) handleMessage(text, listener)
                            }
                        }
                    } else {
                        if (fragOpcode >= 0) throw java.io.IOException("interleaved data frames")
                        if (frame.fin) {
                            if (frame.opcode == WsFrame.OP_TEXT) {
                                val text = decodeUtf8(frame.payload)
                                if (text.isNotBlank()) handleMessage(text, listener)
                            }
                        } else {
                            fragOpcode = frame.opcode
                            frag.write(frame.payload)
                        }
                    }
                }
                else -> {}
            }
            } catch (e: Exception) {
                if (!closed) {
                    listener.onError(VoiceErrors.NETWORK, "invalid websocket message (${e.javaClass.simpleName})")
                    close(1002, "invalid websocket message")
                    listener.onClosed(1002, "invalid websocket message")
                }
                return
            }
        }
        if (!closed) {
            closed = true
            listener.onClosed(0, "connection closed")
        }
    }

    private fun decodeUtf8(bytes: ByteArray): String = Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()

    private fun handleMessage(text: String, listener: Listener) {
        for (ev in GeminiLiveProtocol.parseServer(text)) {
            when (ev.kind) {
                GeminiLiveProtocol.Kind.SETUP_COMPLETE -> {
                    setupReady = true
                    listener.onSetupComplete()
                }
                GeminiLiveProtocol.Kind.AUDIO -> ev.audio?.let { listener.onAudio(it, ev.sampleRate) }
                GeminiLiveProtocol.Kind.INTERRUPTED -> listener.onInterrupted()
                GeminiLiveProtocol.Kind.TURN_COMPLETE -> listener.onTurnComplete()
                GeminiLiveProtocol.Kind.INPUT_TEXT -> listener.onInputText(ev.text)
                GeminiLiveProtocol.Kind.OUTPUT_TEXT -> listener.onOutputText(ev.text)
                GeminiLiveProtocol.Kind.TOOL_CALL -> listener.onToolCall(ev.callId, ev.callName, ev.callArgs)
                GeminiLiveProtocol.Kind.GO_AWAY -> listener.onGoAway()
                GeminiLiveProtocol.Kind.SESSION_RESUMPTION_UPDATE ->
                    listener.onSessionResumptionUpdate(ev.resumptionHandle, ev.resumable)
                GeminiLiveProtocol.Kind.ERROR -> {
                    val c = VoiceErrors.classifyHttp("gemini_live", ev.code, ev.message)
                    listener.onError(c.code.ifBlank { VoiceErrors.SERVER }, sanitizeDetail("${ev.status} HTTP ${ev.code} ${ev.message.take(200)}").take(240))
                }
                else -> {}
            }
        }
    }

    /** Read exactly one frame from the stream. Returns null on clean EOF. */
    private fun readFrame(inp: InputStream): WsFrame.Frame? {
        val h = ByteArray(2)
        if (!readFully(inp, h, 2)) return null
        val b0 = h[0].toInt() and 0xFF
        val b1 = h[1].toInt() and 0xFF
        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        if ((b0 and 0x70) != 0) throw java.io.IOException("unexpected websocket RSV bits")
        if (opcode !in setOf(WsFrame.OP_CONT, WsFrame.OP_TEXT, WsFrame.OP_BINARY, WsFrame.OP_CLOSE, WsFrame.OP_PING, WsFrame.OP_PONG)) {
            throw java.io.IOException("unsupported websocket opcode")
        }
        if (masked) throw java.io.IOException("server websocket frame must not be masked")
        if (opcode >= 0x8 && (b0 and 0x80) == 0) throw java.io.IOException("fragmented websocket control frame")
        var len: Long = (b1 and 0x7F).toLong()
        if (len == 126L) {
            val e = ByteArray(2)
            if (!readFully(inp, e, 2)) return null
            len = (((e[0].toInt() and 0xFF) shl 8) or (e[1].toInt() and 0xFF)).toLong()
            if (len < 126L) throw java.io.IOException("non-minimal websocket frame length")
        } else if (len == 127L) {
            val e = ByteArray(8)
            if (!readFully(inp, e, 8)) return null
            if ((e[0].toInt() and 0x80) != 0) throw java.io.IOException("invalid websocket 64-bit length")
            var v = 0L
            for (i in 0 until 8) v = (v shl 8) or (e[i].toLong() and 0xFF)
            if (v < 65_536L) throw java.io.IOException("non-minimal websocket frame length")
            len = v
        }
        if (len < 0 || len > MAX_FRAME_BYTES) throw java.io.IOException("websocket frame too large")
        if (opcode >= 0x8 && len > 125L) throw java.io.IOException("oversized websocket control frame")
        if (opcode == WsFrame.OP_CLOSE && len == 1L) throw java.io.IOException("invalid close frame payload")
        val mask = if (masked) ByteArray(4).also { if (!readFully(inp, it, 4)) return null } else null
        val payload = ByteArray(len.toInt())
        if (payload.isNotEmpty() && !readFully(inp, payload, payload.size)) return null
        val body = if (mask != null) WsFrame.mask(payload, mask) else payload
        return WsFrame.Frame(fin, opcode, body)
    }

    private companion object {
        const val WEBSOCKET_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"
        const val MAX_FRAME_BYTES = 8L * 1024L * 1024L
        const val MAX_MESSAGE_BYTES = 16L * 1024L * 1024L
        const val MAX_AUDIO_INPUT_BYTES = 64 * 1024
    }

    private fun readFully(inp: InputStream, buf: ByteArray, n: Int): Boolean {
        var off = 0
        while (off < n) {
            val r = try { inp.read(buf, off, n - off) } catch (e: Exception) { -1 }
            if (r <= 0) return false
            off += r
        }
        return true
    }
}
