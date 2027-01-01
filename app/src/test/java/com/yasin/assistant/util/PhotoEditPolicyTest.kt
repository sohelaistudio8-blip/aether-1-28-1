package com.yasin.assistant.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhotoEditPolicyTest {
    @Test fun acceptsBoundedSupportedImage() {
        assertNull(PhotoEditPolicy.validate("Remove the background", "image/jpeg", 1024))
        assertNull(PhotoEditPolicy.validate("Make the lighting warmer", "image/png", 1024))
    }

    @Test fun rejectsBlankAndOversizedPrompts() {
        assertEquals("empty_prompt", PhotoEditPolicy.validate("  ", "image/jpeg", 100))
        assertEquals("prompt_too_long", PhotoEditPolicy.validate("x".repeat(1001), "image/jpeg", 100))
    }

    @Test fun rejectsUnsupportedOrEmptyImage() {
        assertEquals("unsupported_image_type", PhotoEditPolicy.validate("Edit", "application/pdf", 100))
        assertEquals("empty_image", PhotoEditPolicy.validate("Edit", "image/jpeg", 0))
    }

    @Test fun rejectsOversizedSourceImage() {
        assertEquals(
            "image_too_large",
            PhotoEditPolicy.validate("Edit", "image/jpeg", PhotoEditPolicy.MAX_INPUT_BYTES + 1)
        )
    }
}
