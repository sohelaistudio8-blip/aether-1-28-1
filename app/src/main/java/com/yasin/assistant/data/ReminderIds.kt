package com.yasin.assistant.data

import java.util.concurrent.atomic.AtomicInteger

/** Request-code generator for AlarmManager reminders. */
internal object ReminderIds {
    private val sequence = AtomicInteger(
        ((System.currentTimeMillis() xor System.nanoTime()) and 0x7fffffffL).toInt().coerceAtLeast(1)
    )

    /** Returns a positive request code; values do not repeat within this process lifetime. */
    fun next(): Int {
        while (true) {
            val candidate = sequence.getAndIncrement() and Int.MAX_VALUE
            if (candidate != 0) return candidate
        }
    }
}
