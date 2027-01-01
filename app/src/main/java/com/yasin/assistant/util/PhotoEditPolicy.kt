package com.yasin.assistant.util

/** Conservative limits for on-device photo editing requests on low-memory Android phones. */
object PhotoEditPolicy {
    const val MAX_INPUT_BYTES: Int = 10 * 1024 * 1024
    const val MAX_OUTPUT_BYTES: Int = 16 * 1024 * 1024
    const val MAX_PROMPT_CHARS: Int = 1000
    const val MAX_IMAGE_SIDE: Int = 1024

    fun validMimeType(value: String): Boolean = when (value.trim().lowercase()) {
        "image/jpeg", "image/jpg", "image/png", "image/webp", "image/heic", "image/heif" -> true
        else -> false
    }

    fun validate(prompt: String, mimeType: String, inputBytes: Int): String? {
        if (prompt.isBlank()) return "empty_prompt"
        if (prompt.length > MAX_PROMPT_CHARS) return "prompt_too_long"
        if (!validMimeType(mimeType)) return "unsupported_image_type"
        if (inputBytes <= 0) return "empty_image"
        if (inputBytes > MAX_INPUT_BYTES) return "image_too_large"
        return null
    }
}
