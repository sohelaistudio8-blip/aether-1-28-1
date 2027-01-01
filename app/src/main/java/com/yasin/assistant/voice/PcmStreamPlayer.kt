package com.yasin.assistant.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Bounded streaming PCM player for Gemini Live / streamed Gemini TTS.
 * Queue generations make clear() a true barge-in: a chunk already removed from the queue
 * cannot be written after the clear has flushed the AudioTrack.
 */
class PcmStreamPlayer(private val sampleRate: Int = 24000) {
    private val tag = "AETHER_LIVE_PLAYER"
    private data class QueueItem(val generation: Long, val pcm: ByteArray, val end: Boolean = false)

    private val queue = ArrayBlockingQueue<QueueItem>(MAX_QUEUED_CHUNKS)
    private val audioLock = Any()
    private val queueLock = Any()
    @Volatile private var generation = 0L
    @Volatile private var released = false
    @Volatile private var playing = false
    @Volatile private var inFlight = false
    // Counts current-generation items queued OR actively being written/drained.
    private var pendingItems = 0
    @Volatile private var totalWritten = 0L
    // AudioTrack playbackHeadPosition is a wrapping unsigned 32-bit frame counter. This is the
    // last fully-drained head position, used as the baseline for the next utterance.
    @Volatile private var playbackHeadBase = 0L
    @Volatile private var track: AudioTrack? = null
    // Identifies a track already released by release(); runLoop must not release it a second time.
    @Volatile private var externallyReleasedTrack: AudioTrack? = null
    @Volatile private var thread: Thread? = null
    @Volatile var lastError: String = ""
        private set
    @Volatile var droppedChunks: Long = 0L
        private set

    val isPlaying: Boolean get() = playing

    /** Start the writer thread. Repeated calls while it is alive are harmless. */
    @Synchronized
    fun start(app: Context) {
        if (released || thread?.isAlive == true) return
        lastError = ""
        droppedChunks = 0L
        val worker = Thread({ runLoop(app.applicationContext) }, "aether-pcm-play").apply {
            isDaemon = true
        }
        thread = worker
        worker.start()
    }

    /** Queue one immutable PCM16 chunk. Keep latency bounded by dropping the oldest queued chunk. */
    fun enqueue(pcm: ByteArray) {
        if (pcm.isEmpty() || released) return
        val evenSize = pcm.size and -2 // PCM16 must contain whole samples.
        if (evenSize == 0) return
        if (evenSize > MAX_INPUT_CHUNK_BYTES) {
            lastError = "AUDIO_CHUNK_TOO_LARGE"
            droppedChunks++
            return
        }
        synchronized(queueLock) {
            if (released) return
            var offset = 0
            while (offset < evenSize) {
                val count = minOf(MAX_PCM_CHUNK_BYTES, evenSize - offset)
                val item = QueueItem(generation, pcm.copyOfRange(offset, offset + count))
                var queued = queue.offer(item)
                if (!queued) {
                    if (queue.poll() != null) pendingItems--
                    droppedChunks++
                    queued = queue.offer(item)
                }
                if (queued) pendingItems++
                offset += count
            }
        }
    }

    /** No more audio for this answer: enqueue an end marker so the written frames are drained. */
    fun finish() {
        if (released) return
        synchronized(queueLock) {
            if (released) return
            val marker = QueueItem(generation, ByteArray(0), end = true)
            var queued = queue.offer(marker)
            if (!queued) {
                // Preserve prompt turn completion instead of silently losing the end marker.
                if (queue.poll() != null) pendingItems--
                droppedChunks++
                queued = queue.offer(marker)
            }
            if (queued) pendingItems++
        }
    }

    /** Wait until queued and in-flight audio has drained, or the timeout expires. */
    fun waitIdle(timeoutMs: Long): Boolean {
        val end = System.currentTimeMillis() + timeoutMs.coerceAtLeast(0L)
        while (System.currentTimeMillis() < end && !released) {
            if (lastError.isNotBlank() && track == null) return false
            val idle = synchronized(queueLock) { pendingItems == 0 } && !playing && !inFlight
            if (idle) {
                try { Thread.sleep(40) } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return false
                }
                val stillIdle = synchronized(queueLock) { pendingItems == 0 } && !playing && !inFlight
                if (stillIdle) return lastError.isBlank() && droppedChunks == 0L
            }
            try { Thread.sleep(20) } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
        }
        return false
    }

    /** Barge-in: invalidate queued/in-flight generations, then flush AudioTrack under the same lock. */
    fun clear() {
        synchronized(audioLock) {
            synchronized(queueLock) {
                generation++
                queue.clear()
                pendingItems = 0
            }
            // clear() starts a fresh playback generation; an earlier overflow/error must not
            // poison the next utterance's waitIdle() result.
            lastError = ""
            droppedChunks = 0L
            val current = track ?: run {
                playing = false
                inFlight = false
                totalWritten = 0L
                playbackHeadBase = 0L
                return
            }
            try { current.pause() } catch (e: Exception) {}
            try { current.flush() } catch (e: Exception) {}
            totalWritten = 0L
            playbackHeadBase = 0L // AudioTrack.flush() resets the playback head.
            try { current.play() } catch (e: Exception) {
                lastError = "AUDIO_TRACK resume=${e.javaClass.simpleName}"
            }
            playing = false
            inFlight = false
        }
    }

    @Synchronized
    fun release() {
        if (released) return
        released = true
        synchronized(audioLock) {
            synchronized(queueLock) {
                generation++
                queue.clear()
                pendingItems = 0
            }
            val current = track
            track = null
            if (current != null) externallyReleasedTrack = current
            try { current?.pause() } catch (e: Exception) {}
            try { current?.flush() } catch (e: Exception) {}
            try { current?.release() } catch (e: Exception) {}
        }
        val worker = thread
        try { worker?.interrupt() } catch (e: Exception) {}
        if (worker != null && worker !== Thread.currentThread()) {
            try { worker.join(750L) } catch (e: InterruptedException) { Thread.currentThread().interrupt() }
        }
        playing = false
        inFlight = false
        totalWritten = 0L
    }

    private fun buildTrack(): AudioTrack? {
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val min = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
            if (min <= 0) {
                lastError = "AUDIO_TRACK min_buffer=$min"
                return null
            }
            val bufferBytes = maxOf(min * 2, 8192)
            val built = AudioTrack.Builder()
                .setAudioAttributes(attrs)
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(bufferBytes)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (built.state != AudioTrack.STATE_INITIALIZED) {
                val state = built.state
                try { built.release() } catch (e: Exception) {}
                lastError = "AUDIO_TRACK state=$state"
                null
            } else built
        } catch (e: Exception) {
            lastError = "AUDIO_TRACK ${e.javaClass.simpleName}"
            Log.w(tag, "AudioTrack build failed: ${e.javaClass.simpleName}: ${e.message}")
            null
        }
    }

    private fun runLoop(app: Context) {
        var localTrack: AudioTrack? = null
        try {
            localTrack = buildTrack() ?: return
            synchronized(audioLock) {
                if (released) return
                track = localTrack
                val result = try { localTrack.play(); AudioTrack.SUCCESS } catch (e: Exception) {
                    lastError = "AUDIO_TRACK play=${e.javaClass.simpleName}"
                    -1
                }
                if (result != AudioTrack.SUCCESS) {
                    lastError = lastError.ifBlank { "AUDIO_TRACK play=$result" }
                    return
                }
            }

            while (!released) {
                val item = try { queue.poll(250, TimeUnit.MILLISECONDS) }
                catch (e: InterruptedException) { break } ?: continue
                if (!isCurrent(item.generation)) continue
                if (item.end) {
                    try {
                        if (!drain(localTrack, item.generation) && lastError.isBlank()) {
                            lastError = "audio_drain_timeout"
                        }
                        playing = false
                    } finally {
                        completeItem(item.generation)
                    }
                    continue
                }

                inFlight = true
                try {
                    var offset = 0
                    while (offset < item.pcm.size && !released) {
                        val count = minOf(1920, item.pcm.size - offset) // 40 ms at 24 kHz mono PCM16.
                        var writtenBytes = 0
                        var stopChunk = false
                        val writeDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
                        while (writtenBytes == 0 && !stopChunk && !released) {
                            synchronized(audioLock) {
                                val current = track
                                val valid = synchronized(queueLock) { item.generation == generation }
                                if (current == null || !valid) {
                                    stopChunk = true
                                } else {
                                    // Non-blocking writes keep clear()/barge-in from waiting on a
                                    // potentially stalled audio HAL while audioLock is held.
                                    val written = current.write(item.pcm, offset, count, AudioTrack.WRITE_NON_BLOCKING)
                                    if (written > 0) {
                                        writtenBytes = written
                                        totalWritten += written
                                        playing = true
                                    } else if (written < 0) {
                                        lastError = "audio_write_$written"
                                        stopChunk = true
                                    }
                                }
                            }
                            if (writtenBytes == 0 && !stopChunk && System.nanoTime() >= writeDeadline) {
                                lastError = "audio_write_timeout"
                                stopChunk = true
                            } else if (writtenBytes == 0 && !stopChunk) {
                                try { Thread.sleep(5L) } catch (e: InterruptedException) {
                                    Thread.currentThread().interrupt()
                                    stopChunk = true
                                }
                            }
                        }
                        if (stopChunk) break
                        // AudioTrack may legally write fewer bytes than requested; never skip a tail.
                        offset += writtenBytes
                    }
                } finally {
                    inFlight = false
                    completeItem(item.generation)
                }
            }
        } catch (e: Exception) {
            if (!released) Log.w(tag, "player loop error: ${e.javaClass.simpleName}: ${e.message}")
            if (!released && lastError.isBlank()) lastError = "PLAYER_${e.javaClass.simpleName}"
        } finally {
            synchronized(audioLock) {
                val current = when {
                    localTrack == null -> null
                    track === localTrack -> localTrack.also { track = null }
                    externallyReleasedTrack === localTrack -> null
                    track == null -> localTrack // Track was built but release() ran before it was published.
                    else -> null
                }
                if (current != null) {
                    externallyReleasedTrack = current
                    try { current.stop() } catch (e: Exception) {}
                    try { current.release() } catch (e: Exception) {}
                }
            }
            playing = false
            inFlight = false
            if (thread === Thread.currentThread()) thread = null
        }
    }

    private fun isCurrent(itemGeneration: Long): Boolean =
        synchronized(queueLock) { !released && itemGeneration == generation }

    private fun completeItem(itemGeneration: Long) {
        synchronized(queueLock) {
            if (itemGeneration == generation && pendingItems > 0) pendingItems--
        }
    }

    private fun drain(audioTrack: AudioTrack, streamGeneration: Long): Boolean {
        val frames = totalWritten / 2
        if (frames <= 0) return true
        val baseline = playbackHeadBase
        val waitStart = System.currentTimeMillis()
        val maxWait = (frames * 1000L / sampleRate) + 1500L
        try {
            while (!released && generation == streamGeneration && System.currentTimeMillis() - waitStart < maxWait) {
                val head = audioTrack.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                val playedSinceBaseline = PlaybackHeadClock.framesSince(baseline, head)
                if (playedSinceBaseline >= frames) {
                    if (generation == streamGeneration) {
                        playbackHeadBase = head
                        totalWritten = 0L
                    }
                    return true
                }
                Thread.sleep(20)
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            return released || generation != streamGeneration
        } catch (e: Exception) {
            if (!released && generation == streamGeneration) lastError = "audio_drain_${e.javaClass.simpleName}"
            return released || generation != streamGeneration
        }
        if (released || generation != streamGeneration) return true // Deliberate stop/barge-in.
        lastError = "audio_drain_timeout"
        return false
    }

    private companion object {
        // At 40 ms per packet this is 2.56 seconds maximum queued audio.
        const val MAX_QUEUED_CHUNKS = 64
        const val MAX_PCM_CHUNK_BYTES = 1920 // 40 ms at 24 kHz mono PCM16.
        const val MAX_INPUT_CHUNK_BYTES = 256 * 1024
    }
}
