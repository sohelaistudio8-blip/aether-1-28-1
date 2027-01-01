package com.yasin.assistant.util

import com.yasin.assistant.data.ReminderIds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReminderIdsTest {
    @Test
    fun generatedRequestCodesArePositiveAndUniqueWithinTheTestBatch() {
        val values = List(10_000) { ReminderIds.next() }
        assertTrue(values.all { it > 0 })
        assertEquals(values.size, values.toSet().size)
    }
}
