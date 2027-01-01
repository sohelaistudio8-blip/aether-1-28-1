package com.yasin.assistant.voice

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * 1.26.0: minimal RFC 6455 frame codec (no third-party library). Pure Kotlin, unit tested.
 * Client frames are always masked; server frames are not. Handles 7-bit, 16-bit and 64-bit
 * payload lengths and FIN = false continuation frames (the caller joins them).
 */
object WsFrame {
    const val OP_TEXT = 0x1
    const val OP_BINARY = 0x2
    const val OP_CLOSE = 0x8
    const val OP_PING = 0x9
    const val OP_PONG = 0xA
    const val OP_CONT = 0x0
    const val MAX_PAYLOAD_BYTES = 8 * 1024 * 1024

    data class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

    data class Decoded(val frame: Frame, val consumed: Int)

    fun mask(payload: ByteArray, mask: ByteArray): ByteArray {
        require(mask.size == 4) { "WebSocket masking keys must be exactly 4 bytes" }
        val out = ByteArray(payload.size)
        for (i in payload.indices) {
            out[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
        }
        return out
    }

    /** Build one masked client frame. */
    fun encodeClient(opcode: Int, payload: ByteArray, maskKey: ByteArray): ByteArray {
        require(opcode in setOf(OP_CONT, OP_TEXT, OP_BINARY, OP_CLOSE, OP_PING, OP_PONG)) { "Invalid WebSocket opcode" }
        require(maskKey.size == 4) { "WebSocket client frames require a 4-byte masking key" }
        require(payload.size <= MAX_PAYLOAD_BYTES) { "WebSocket payload too large" }
        require(opcode < 0x8 || payload.size <= 125) { "WebSocket control payload exceeds 125 bytes" }
        val out = ByteArrayOutputStream(payload.size + 14)
        out.write(0x80 or (opcode and 0x0F))
        val len = payload.size
        when {
            len <= 125 -> out.write(0x80 or len)
            len <= 0xFFFF -> {
                out.write(0x80 or 126)
                out.write((len shr 8) and 0xFF)
                out.write(len and 0xFF)
            }
            else -> {
                out.write(0x80 or 127)
                var v = len.toLong()
                val bytes = ByteArray(8)
                for (i in 7 downTo 0) { bytes[i] = (v and 0xFF).toByte(); v = v shr 8 }
                out.write(bytes)
            }
        }
        out.write(maskKey, 0, 4)
        out.write(mask(payload, maskKey))
        return out.toByteArray()
    }

    /** Decode one server frame starting at [offset]. Returns null when more bytes are needed. */
    fun decodeServer(buf: ByteArray, offset: Int = 0): Decoded? {
        if (offset < 0 || offset + 2 > buf.size) return null
        val b0 = buf[offset].toInt() and 0xFF
        val b1 = buf[offset + 1].toInt() and 0xFF
        val fin = (b0 and 0x80) != 0
        val opcode = b0 and 0x0F
        val masked = (b1 and 0x80) != 0
        require((b0 and 0x70) == 0) { "Unexpected RSV bits without negotiated extensions" }
        require(opcode in setOf(OP_CONT, OP_TEXT, OP_BINARY, OP_CLOSE, OP_PING, OP_PONG)) { "Invalid WebSocket opcode" }
        require(!masked) { "Server WebSocket frames must not be masked" }
        if (opcode >= 0x8) require(fin) { "Fragmented WebSocket control frame" }
        var len = (b1 and 0x7F).toLong()
        var pos = offset + 2
        if (len == 126L) {
            if (pos + 2 > buf.size) return null
            len = (((buf[pos].toInt() and 0xFF) shl 8) or (buf[pos + 1].toInt() and 0xFF)).toLong()
            pos += 2
            require(len >= 126L) { "Non-minimal WebSocket payload length" }
        } else if (len == 127L) {
            if (pos + 8 > buf.size) return null
            require((buf[pos].toInt() and 0x80) == 0) { "Invalid 64-bit WebSocket payload length" }
            var v = 0L
            for (i in 0 until 8) v = (v shl 8) or (buf[pos + i].toLong() and 0xFF)
            require(v >= 65_536L) { "Non-minimal WebSocket payload length" }
            require(v <= MAX_PAYLOAD_BYTES.toLong()) { "WebSocket payload too large" }
            len = v
            pos += 8
        }
        if (opcode >= 0x8 && len > 125L) throw IllegalArgumentException("WebSocket control payload exceeds 125 bytes")
        val size = len.toInt()
        if (pos + size > buf.size) return null
        val payload = buf.copyOfRange(pos, pos + size)
        return Decoded(Frame(fin, opcode, payload), pos + size - offset)
    }

    /** Close frame payload: 2-byte big-endian status code + valid UTF-8 reason (max 123 bytes). */
    fun closePayload(code: Int, reason: String = ""): ByteArray {
        require(isValidCloseCode(code)) { "Invalid WebSocket close code" }
        val safeReason = StringBuilder()
        // Bound work before converting one code point at a time so malicious callers cannot force
        // an unbounded close-frame preparation loop.
        for (char in reason.take(512)) {
            val candidate = safeReason.toString() + char
            if (candidate.toByteArray(Charsets.UTF_8).size > 123) break
            safeReason.append(char)
        }
        val r = safeReason.toString().toByteArray(Charsets.UTF_8)
        val out = ByteArray(2 + r.size)
        out[0] = ((code shr 8) and 0xFF).toByte()
        out[1] = (code and 0xFF).toByte()
        System.arraycopy(r, 0, out, 2, r.size)
        return out
    }

    fun isValidCloseCode(code: Int): Boolean =
        (code in 1000..1014 && code !in setOf(1004, 1005, 1006)) || code in 3000..4999

    /** Parse a close frame payload into (code, reason), rejecting invalid status/UTF-8. */
    fun parseClose(payload: ByteArray): Pair<Int, String> {
        if (payload.isEmpty()) return 1005 to ""
        require(payload.size >= 2) { "Invalid one-byte WebSocket close payload" }
        val code = ((payload[0].toInt() and 0xFF) shl 8) or (payload[1].toInt() and 0xFF)
        require(isValidCloseCode(code)) { "Invalid WebSocket close code" }
        val reason = if (payload.size > 2) {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(payload, 2, payload.size - 2)).toString()
        } else ""
        return code to reason
    }
}
