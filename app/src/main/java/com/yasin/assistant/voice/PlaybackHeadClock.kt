package com.yasin.assistant.voice

/** Arithmetic for Android AudioTrack's unsigned 32-bit playbackHeadPosition counter. */
internal object PlaybackHeadClock {
    private const val COUNTER_MASK = 0xFFFF_FFFFL

    /** Frames played since [baseline], including one unsigned 32-bit counter wrap. */
    fun framesSince(baseline: Long, current: Long): Long = (current - baseline) and COUNTER_MASK
}
