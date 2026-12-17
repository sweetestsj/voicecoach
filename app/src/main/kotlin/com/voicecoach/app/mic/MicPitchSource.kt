package com.voicecoach.app.mic

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.voicecoach.core.pitch.PitchFrameResult
import com.voicecoach.core.pitch.YinPitchDetector
import com.voicecoach.core.state.MonotonicGeneration
import com.voicecoach.core.synth.WarmPianoSynth
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive

/**
 * Parked-mode live microphone pitch stream. Never opened in Drive Mode.
 */
interface MicPitchSource {
    val sampleRateHz: Int
    fun pitchFrames(): Flow<PitchFrameResult>
    fun stop()
}

/**
 * [AudioRecord]-backed live 16-bit mono PCM pitch analyzer feeding `:core` [YinPitchDetector].
 *
 * Guarded by [MonotonicGeneration] (`gen++`) and synchronized [RecordHandle] lifecycle so
 * rapid stops/tab-switches release mic hardware cleanly without crashing or throwing on
 * missing permission / unavailable hardware.
 */
class AudioRecordMicPitchSource(
    private val appContext: Context,
    private val detector: YinPitchDetector = YinPitchDetector(),
    override val sampleRateHz: Int = WarmPianoSynth.DEFAULT_SAMPLE_RATE_HZ,
    private val frameSizeSamples: Int = DEFAULT_FRAME_SIZE_SAMPLES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : MicPitchSource {

    private class RecordHandle(val record: AudioRecord) {
        var released: Boolean = false
    }

    private val lock = Any()
    private val captureGen = MonotonicGeneration(0L)

    @Volatile
    private var activeHandle: RecordHandle? = null

    override fun pitchFrames(): Flow<PitchFrameResult> = flow {
        if (!hasRecordPermission() ||
            sampleRateHz !in YinPitchDetector.MIN_SAMPLE_RATE_HZ..YinPitchDetector.MAX_SAMPLE_RATE_HZ ||
            frameSizeSamples < MIN_FRAME_SAMPLES
        ) {
            return@flow
        }

        val token: Long
        val prevHandle: RecordHandle?
        synchronized(lock) {
            token = captureGen.next()
            prevHandle = activeHandle
            activeHandle = null
        }
        prevHandle?.let(::stopRecordSafely)

        val created = createAudioRecord() ?: return@flow
        val handle = RecordHandle(created)
        synchronized(lock) {
            if (!captureGen.isCurrent(token)) {
                releaseRecordSafely(handle)
                return@flow
            }
            activeHandle = handle
        }

        try {
            val started = runCatching {
                created.startRecording()
                created.recordingState == AudioRecord.RECORDSTATE_RECORDING
            }.getOrDefault(false)
            if (!started) {
                return@flow
            }

            val buffer = ShortArray(frameSizeSamples)
            while (currentCoroutineContext().isActive && captureGen.isCurrent(token)) {
                val readCount = readFullFrame(created, buffer, token)
                if (readCount <= 0 || !captureGen.isCurrent(token)) break
                val slice = if (readCount == buffer.size) buffer else buffer.copyOf(readCount)
                val pitch = detector.detect(slice, sampleRateHz)
                if (!captureGen.isCurrent(token)) break
                emit(pitch)
            }
        } finally {
            synchronized(lock) {
                if (activeHandle === handle) {
                    activeHandle = null
                }
            }
            releaseRecordSafely(handle)
        }
    }.flowOn(ioDispatcher)

    override fun stop() {
        val handleToStop: RecordHandle?
        synchronized(lock) {
            captureGen.next()
            handleToStop = activeHandle
            activeHandle = null
        }
        handleToStop?.let(::stopRecordSafely)
    }

    private fun hasRecordPermission(): Boolean {
        return runCatching {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    private suspend fun readFullFrame(
        record: AudioRecord,
        buffer: ShortArray,
        token: Long,
    ): Int {
        var offset = 0
        while (offset < buffer.size &&
            currentCoroutineContext().isActive &&
            captureGen.isCurrent(token)
        ) {
            val n = runCatching {
                record.read(buffer, offset, buffer.size - offset)
            }.getOrDefault(-1)
            if (n <= 0) {
                return if (offset > 0) offset else n
            }
            offset += n
        }
        return offset
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(): AudioRecord? {
        val minBuf = runCatching {
            AudioRecord.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            )
        }.getOrDefault(-1)
        if (minBuf <= 0) return null

        val bufferBytes = maxOf(minBuf * 2, frameSizeSamples * 2 * 2)
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.MIC,
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    sampleRateHz,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufferBytes,
                )
            }.getOrNull() ?: continue

            if (candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate.release() }
        }
        return null
    }

    private fun stopRecordSafely(handle: RecordHandle) {
        synchronized(handle) {
            if (!handle.released) {
                runCatching {
                    if (handle.record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        handle.record.stop()
                    }
                }
            }
        }
    }

    private fun releaseRecordSafely(handle: RecordHandle) {
        synchronized(handle) {
            if (handle.released) return
            handle.released = true
            runCatching {
                if (handle.record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    handle.record.stop()
                }
            }
            runCatching { handle.record.release() }
        }
    }

    companion object {
        const val DEFAULT_FRAME_SIZE_SAMPLES: Int = 2_048
        private const val MIN_FRAME_SAMPLES: Int = 512
    }
}
