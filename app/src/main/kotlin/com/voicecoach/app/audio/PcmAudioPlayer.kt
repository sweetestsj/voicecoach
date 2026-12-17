package com.voicecoach.app.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import com.voicecoach.core.state.MonotonicGeneration
import com.voicecoach.core.synth.WarmPianoSynth
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Abstraction for audio-out PCM playback in Drive Mode (never opens any microphone).
 */
interface PcmAudioPlayer {
    val sampleRateHz: Int
    fun setVolume(volume: Float)
    suspend fun playPcm(samples: ShortArray, sampleRateHz: Int = this.sampleRateHz)
    fun stopImmediately()
    fun release()
}

/**
 * [AudioTrack]-backed 16-bit PCM player using `USAGE_MEDIA` / `CONTENT_TYPE_MUSIC` for
 * stereo Bluetooth A2DP compatibility, smooth AudioFocus ducking, and fail-closed safety.
 */
class AudioTrackPcmPlayer internal constructor(
    override val sampleRateHz: Int = WarmPianoSynth.DEFAULT_SAMPLE_RATE_HZ,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val trackFactory: ((Int) -> AudioTrack?)?,
) : PcmAudioPlayer {

    constructor(
        sampleRateHz: Int = WarmPianoSynth.DEFAULT_SAMPLE_RATE_HZ,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        sampleRateHz = sampleRateHz,
        ioDispatcher = ioDispatcher,
        trackFactory = null,
    )

    private class TrackHandle(val track: AudioTrack) {
        var released: Boolean = false
    }

    private val trackLock = Any()
    private val playGeneration = MonotonicGeneration(0L)

    @Volatile
    private var currentVolume: Float = 1.0f

    @Volatile
    private var activeHandle: TrackHandle? = null

    @Volatile
    private var activeCompletion: CompletableDeferred<Unit>? = null

    @Volatile
    private var released: Boolean = false

    override fun setVolume(volume: Float) {
        if (!volume.isFinite()) return
        val clamped = volume.coerceIn(0.0f, 1.0f)
        val handle = synchronized(trackLock) {
            currentVolume = clamped
            activeHandle
        }
        if (handle != null) {
            synchronized(handle) {
                if (!handle.released) {
                    runCatching { handle.track.setVolume(clamped) }
                }
            }
        }
    }

    override suspend fun playPcm(samples: ShortArray, sampleRateHz: Int) {
        if (released ||
            samples.isEmpty() ||
            sampleRateHz !in WarmPianoSynth.MIN_SAMPLE_RATE_HZ..WarmPianoSynth.MAX_SAMPLE_RATE_HZ
        ) {
            return
        }

        val token: Long
        val supersededHandle: TrackHandle?
        val supersededCompletion: CompletableDeferred<Unit>?
        synchronized(trackLock) {
            if (released) return
            token = playGeneration.next()
            supersededHandle = activeHandle
            supersededCompletion = activeCompletion
            activeHandle = null
            activeCompletion = null
        }
        supersededCompletion?.complete(Unit)
        supersededHandle?.let(::stopTrackSafely)

        withContext(ioDispatcher) {
            var handle: TrackHandle? = null
            val completion = CompletableDeferred<Unit>()
            try {
                val expectedDurationMs = (samples.size.toLong() * 1_000L) / sampleRateHz.toLong()
                val createdTrack = if (trackFactory != null) {
                    runCatching { trackFactory.invoke(sampleRateHz) }.getOrNull()
                } else {
                    createAudioTrack(sampleRateHz)
                }
                if (createdTrack == null) {
                    // Fail closed gracefully with a cancellable timed delay so unavailable audio
                    // hardware does not zip an entire 15-minute routine to COMPLETED in milliseconds.
                    awaitCancellableFallback(token, completion, expectedDurationMs)
                    return@withContext
                }
                val newHandle = TrackHandle(createdTrack)
                handle = newHandle

                val prevHandle: TrackHandle?
                val prevCompletion: CompletableDeferred<Unit>?
                val mainHandler = runCatching {
                    Looper.getMainLooper()?.let { Handler(it) }
                }.getOrNull()
                val startedVolume: Float
                synchronized(trackLock) {
                    if (released || !playGeneration.isCurrent(token)) {
                        releaseTrackSafely(newHandle)
                        handle = null
                        return@withContext
                    }
                    prevHandle = activeHandle?.takeIf { it !== newHandle }
                    prevCompletion = activeCompletion?.takeIf { it !== completion }
                    activeHandle = newHandle
                    activeCompletion = completion
                    startedVolume = currentVolume
                }
                prevCompletion?.complete(Unit)
                prevHandle?.let(::stopTrackSafely)

                val playbackStarted = runCatching {
                    createdTrack.setVolume(startedVolume)
                    createdTrack.setNotificationMarkerPosition(samples.size)
                    createdTrack.setPlaybackPositionUpdateListener(
                        object : AudioTrack.OnPlaybackPositionUpdateListener {
                            override fun onMarkerReached(t: AudioTrack?) {
                                completion.complete(Unit)
                            }

                            override fun onPeriodicNotification(t: AudioTrack?) = Unit
                        },
                        mainHandler,
                    )
                    createdTrack.play()
                }.isSuccess

                if (!playbackStarted) {
                    synchronized(trackLock) {
                        if (activeHandle === newHandle) activeHandle = null
                        if (activeCompletion === completion) activeCompletion = null
                    }
                    releaseTrackSafely(newHandle)
                    handle = null
                    return@withContext
                }

                val chunkSize = CHUNK_SAMPLES
                var offset = 0
                while (offset < samples.size &&
                    currentCoroutineContext().isActive &&
                    playGeneration.isCurrent(token) &&
                    !released
                ) {
                    val toWrite = minOf(chunkSize, samples.size - offset)
                    val written = runCatching {
                        createdTrack.write(samples, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                    }.getOrDefault(-1)
                    if (written <= 0) break
                    offset += written
                }

                if (offset >= samples.size &&
                    currentCoroutineContext().isActive &&
                    playGeneration.isCurrent(token) &&
                    !released
                ) {
                    withTimeoutOrNull(expectedDurationMs.coerceAtLeast(50L) + 150L) {
                        completion.await()
                    }
                }
            } finally {
                completion.complete(Unit)
                synchronized(trackLock) {
                    if (activeHandle === handle) {
                        activeHandle = null
                    }
                    if (activeCompletion === completion) {
                        activeCompletion = null
                    }
                }
                handle?.let(::releaseTrackSafely)
            }
        }
    }

    override fun stopImmediately() {
        val handleToStop: TrackHandle?
        val completionToWake: CompletableDeferred<Unit>?
        synchronized(trackLock) {
            playGeneration.next()
            handleToStop = activeHandle
            completionToWake = activeCompletion
            activeHandle = null
            activeCompletion = null
        }
        completionToWake?.complete(Unit)
        handleToStop?.let(::stopTrackSafely)
    }

    override fun release() {
        released = true
        stopImmediately()
    }

    private suspend fun awaitCancellableFallback(
        token: Long,
        completion: CompletableDeferred<Unit>,
        expectedDurationMs: Long,
    ) {
        val safeDelayMs = expectedDurationMs.coerceIn(0L, MAX_FALLBACK_DELAY_MS)
        if (safeDelayMs <= 0L) return
        val supersededCompletion: CompletableDeferred<Unit>?
        synchronized(trackLock) {
            if (released || !playGeneration.isCurrent(token)) return
            supersededCompletion = activeCompletion?.takeIf { it !== completion }
            activeCompletion = completion
        }
        supersededCompletion?.complete(Unit)
        withTimeoutOrNull(safeDelayMs) {
            completion.await()
        }
    }

    private fun stopTrackSafely(handle: TrackHandle) {
        synchronized(handle) {
            if (!handle.released) {
                runCatching {
                    handle.track.pause()
                    handle.track.flush()
                    handle.track.stop()
                }
            }
        }
    }

    private fun releaseTrackSafely(handle: TrackHandle) {
        synchronized(handle) {
            if (handle.released) return
            handle.released = true
            runCatching {
                handle.track.pause()
                handle.track.flush()
                handle.track.stop()
            }
            runCatching { handle.track.release() }
        }
    }

    private fun createAudioTrack(rateHz: Int): AudioTrack? {
        return runCatching {
            val minBuf = AudioTrack.getMinBufferSize(
                rateHz,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
            if (minBuf <= 0) return null
            val bufferSizeBytes = maxOf(minBuf * 2, CHUNK_SAMPLES * 2)
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rateHz)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build()
            val built = AudioTrack.Builder()
                .setAudioAttributes(attributes)
                .setAudioFormat(format)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bufferSizeBytes)
                .build()
            if (built.state != AudioTrack.STATE_INITIALIZED) {
                runCatching { built.release() }
                null
            } else {
                built
            }
        }.getOrNull()
    }

    private companion object {
        const val CHUNK_SAMPLES: Int = 2_048
        const val MAX_FALLBACK_DELAY_MS: Long = 60_000L
    }
}
