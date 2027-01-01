package com.yasin.assistant.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.yasin.assistant.data.Prefs
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Free image generation uses Pollinations only. It never silently falls back to a paid Gemini
 * image model. Existing-photo editing is a separate explicit Gemini action with a cost warning.
 */
object ImageGen {

    private const val MAX_IMAGE_RESPONSE_BYTES = 16 * 1024 * 1024
    private val activeConnection = java.util.concurrent.atomic.AtomicReference<HttpURLConnection?>(null)

    /** Disconnect the current image request immediately when the user presses Stop. */
    fun cancelActive() {
        try { activeConnection.getAndSet(null)?.disconnect() } catch (_: Exception) {}
    }
    private const val MAX_JSON_RESPONSE_BYTES = 24 * 1024 * 1024
    private const val IMAGE_MODEL = "gemini-3.1-flash-image"

    fun generate(prompt: String, w: Int, h: Int): Bitmap? = pollinations(prompt, w, h)

    /**
     * Edits a user-selected source image with Gemini image generation. The source image is sent
     * only after the user explicitly chooses the Edit photo action and submits an edit prompt.
     * No keyless image service receives the user's original photo.
     */
    fun edit(prefs: Prefs, imageBytes: ByteArray, mimeType: String, prompt: String): Bitmap? {
        val key = prefs.keyFor("gemini").trim()
        if (key.isBlank()) return null
        val invalid = com.yasin.assistant.util.PhotoEditPolicy.validate(prompt, mimeType, imageBytes.size)
        if (invalid != null) return null
        return geminiImageEdit(key, imageBytes, mimeType.trim().lowercase(), prompt.trim())
    }

    private fun readBounded(input: java.io.InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream(minOf(maxBytes, 64 * 1024))
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            if (n == 0) continue
            total += n
            if (total > maxBytes) return null
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    /** Decode with a sample size before allocating the full image; cap the decoded side to 1536px. */
    private fun decodeBounded(bytes: ByteArray, maxSide: Int = 1536): Bitmap? {
        if (bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxSide && sample < 1024) sample *= 2
            val decoded = BitmapFactory.decodeByteArray(
                bytes, 0, bytes.size,
                BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            ) ?: return null
            val side = maxOf(decoded.width, decoded.height)
            if (side <= maxSide) decoded else {
                val scale = maxSide.toFloat() / side.toFloat()
                val resized = Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                if (resized !== decoded) decoded.recycle()
                resized
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun pollinations(prompt: String, w: Int, h: Int): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            val seed = (System.currentTimeMillis() % 1000000).toInt()
            val enc = URLEncoder.encode(prompt.take(700), "UTF-8").replace("+", "%20")
            val url = URL("https://image.pollinations.ai/prompt/$enc?width=$w&height=$h&seed=$seed&nologo=true&model=flux")
            conn = url.openConnection() as HttpURLConnection
            activeConnection.set(conn)
            conn.requestMethod = "GET"
            conn.connectTimeout = 15000
            conn.readTimeout = 90000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "AETHER-Android")
            conn.setRequestProperty("Accept", "image/*")
            val code = conn.responseCode
            if (code !in 200..299 || !conn.contentType.orEmpty().startsWith("image/", true)) return null
            val bytes = conn.inputStream.use { readBounded(it, MAX_IMAGE_RESPONSE_BYTES) } ?: return null
            if (bytes.size < 2000) return null
            decodeBounded(bytes)
        } catch (_: Exception) {
            null
        } finally {
            conn?.let {
                activeConnection.compareAndSet(it, null)
                it.disconnect()
            }
        }
    }

    private fun geminiImageEdit(key: String, imageBytes: ByteArray, mimeType: String, prompt: String): Bitmap? {
        return try {
            val encoded = Base64.encodeToString(imageBytes, Base64.NO_WRAP)
            val parts = JSONArray()
                .put(JSONObject().put("text", "Edit the supplied image according to these instructions. Preserve the original subject's identity, facial features, pose and important details unless the user explicitly asks to change them. Return the edited image, not just editing advice. Instructions: ${prompt.take(com.yasin.assistant.util.PhotoEditPolicy.MAX_PROMPT_CHARS)}"))
                .put(JSONObject().put("inline_data", JSONObject().put("mime_type", mimeType).put("data", encoded)))
            val body = JSONObject()
                .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
                .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("TEXT").put("IMAGE")))
            geminiImageRequest(key, body)
        } catch (_: Exception) {
            null
        }
    }

    private fun geminiImageRequest(key: String, body: JSONObject): Bitmap? {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL("https://generativelanguage.googleapis.com/v1beta/models/$IMAGE_MODEL:generateContent")
            conn = url.openConnection() as HttpURLConnection
            activeConnection.set(conn)
            conn.requestMethod = "POST"
            conn.connectTimeout = 15000
            conn.readTimeout = 90000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            // Keep credentials out of URLs, which are more likely to be copied into diagnostics.
            conn.setRequestProperty("x-goog-api-key", key.trim())
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                try { conn.errorStream?.close() } catch (_: Exception) {}
                return null
            }
            val bytes = conn.inputStream.use { readBounded(it, MAX_JSON_RESPONSE_BYTES) } ?: return null
            val text = String(bytes, Charsets.UTF_8)
            val parts = JSONObject(text).optJSONArray("candidates")?.optJSONObject(0)
                ?.optJSONObject("content")?.optJSONArray("parts") ?: return null
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                val inline = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data") ?: continue
                val data = inline.optString("data")
                if (data.isEmpty()) continue
                val decoded = try { Base64.decode(data, Base64.DEFAULT) } catch (_: Exception) { continue }
                if (decoded.size > MAX_IMAGE_RESPONSE_BYTES) continue
                decodeBounded(decoded)?.let { return it }
            }
            null
        } catch (_: Exception) {
            null
        } finally {
            conn?.let {
                activeConnection.compareAndSet(it, null)
                it.disconnect()
            }
        }
    }
}
