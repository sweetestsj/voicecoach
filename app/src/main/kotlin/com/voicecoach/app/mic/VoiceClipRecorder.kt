package com.voicecoach.app.mic

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import androidx.core.content.ContextCompat
import com.voicecoach.core.state.MonotonicGeneration
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface ClipRecordingResult {
    data class Saved(val filePath: String, val durationMs: Long) : ClipRecordingResult
    data object Cancelled : ClipRecordingResult
    data class Failed(val reason: String) : ClipRecordingResult
}

/**
 * Parked-mode standardized AAC `.m4a` Voice Time Machine recorder. Never opened in Drive Mode.
 */
interface VoiceClipRecorder {
    suspend fun startRecording(clipId: String): Boolean
    suspend fun stopAndSave(): ClipRecordingResult
    suspend fun cancelAndDelete()
}

/**
 * [MediaRecorder]-backed recorder saving standardized MPEG-4 / AAC (`44100 Hz`, `96 kbps`, mono)
 * Voice Time Machine clips into app-private `filesDir/voice_clips/clip_<timestamp>.m4a`.
 *
 * All start/stop/cancel transitions are serialized via [recorderMutex] and guarded by
 * [MonotonicGeneration] (`gen++`), deleting partial files cleanly on cancel or failure.
 */
class MediaRecorderClipRecorder(
    private val appContext: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockEpochMs: () -> Long = { System.currentTimeMillis() },
) : VoiceClipRecorder {

    private data class ActiveRecording(
        val token: Long,
        val recorder: MediaRecorder,
        val outputFile: File,
        val startedAtMs: Long,
    )

    private val recorderMutex = Mutex()
    private val recordGen = MonotonicGeneration(0L)
    private var activeRecording: ActiveRecording? = null

    override suspend fun startRecording(clipId: String): Boolean {
        return withContext(ioDispatcher) {
            recorderMutex.withLock {
                if (!hasRecordPermission()) {
                    return@withLock false
                }

                // Cancel and clean up any prior active clip before starting a new one.
                cancelActiveLocked()

                val token = recordGen.next()
                val dir = File(appContext.filesDir, CLIPS_DIR_NAME)
                val dirReady = runCatching { dir.exists() || dir.mkdirs() }.getOrDefault(false)
                if (!dirReady) {
                    return@withLock false
                }

                val timestamp = clockEpochMs().coerceAtLeast(0L)
                val outputFile = resolveClipFile(dir, clipId, timestamp)

                val sources = intArrayOf(
                    MediaRecorder.AudioSource.VOICE_RECOGNITION,
                    MediaRecorder.AudioSource.MIC,
                )
                for (source in sources) {
                    val recorder = buildRecorder() ?: continue
                    val started = runCatching {
                        recorder.setAudioSource(source)
                        recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                        recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                        recorder.setAudioSamplingRate(SAMPLE_RATE_HZ)
                        recorder.setAudioEncodingBitRate(BIT_RATE_BPS)
                        recorder.setAudioChannels(CHANNELS)
                        recorder.setOutputFile(outputFile.absolutePath)
                        recorder.prepare()
                        recorder.start()
                    }.isSuccess

                    if (started) {
                        activeRecording = ActiveRecording(
                            token = token,
                            recorder = recorder,
                            outputFile = outputFile,
                            startedAtMs = timestamp,
                        )
                        return@withLock true
                    }

                    runCatching { recorder.reset() }
                    runCatching { recorder.release() }
                    runCatching { outputFile.delete() }
                }

                false
            }
        }
    }

    override suspend fun stopAndSave(): ClipRecordingResult {
        return withContext(ioDispatcher) {
            recorderMutex.withLock {
                val active = activeRecording
                    ?: return@withLock ClipRecordingResult.Failed("No active clip recording")
                activeRecording = null

                if (!recordGen.isCurrent(active.token)) {
                    releaseAndDeleteLocked(active)
                    return@withLock ClipRecordingResult.Cancelled
                }

                val stoppedOk = runCatching {
                    active.recorder.stop()
                }.isSuccess
                runCatching { active.recorder.reset() }
                runCatching { active.recorder.release() }

                val existsAndNonEmpty = stoppedOk &&
                    runCatching { active.outputFile.exists() && active.outputFile.length() > 0L }
                        .getOrDefault(false)

                if (!existsAndNonEmpty) {
                    runCatching { active.outputFile.delete() }
                    return@withLock ClipRecordingResult.Failed("Clip recording failed to finalize")
                }

                val durationMs = (clockEpochMs() - active.startedAtMs).coerceAtLeast(0L)
                ClipRecordingResult.Saved(
                    filePath = active.outputFile.absolutePath,
                    durationMs = durationMs,
                )
            }
        }
    }

    override suspend fun cancelAndDelete() {
        withContext(ioDispatcher) {
            recorderMutex.withLock {
                recordGen.next()
                cancelActiveLocked()
            }
        }
    }

    private fun cancelActiveLocked() {
        val active = activeRecording ?: return
        activeRecording = null
        releaseAndDeleteLocked(active)
    }

    private fun releaseAndDeleteLocked(active: ActiveRecording) {
        runCatching { active.recorder.stop() }
        runCatching { active.recorder.reset() }
        runCatching { active.recorder.release() }
        runCatching { active.outputFile.delete() }
    }

    private fun buildRecorder(): MediaRecorder? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(appContext)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
        }.getOrNull()
    }

    private fun resolveClipFile(dir: File, clipId: String, timestamp: Long): File {
        val baseName = "clip_$timestamp.m4a"
        val primary = File(dir, baseName)
        if (!primary.exists()) return primary
        val sanitized = clipId.filter { it.isLetterOrDigit() || it == '_' || it == '-' }.take(24)
        val suffix = sanitized.ifEmpty { "v" }
        return File(dir, "clip_${timestamp}_$suffix.m4a")
    }

    private fun hasRecordPermission(): Boolean {
        return runCatching {
            ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)
    }

    companion object {
        const val CLIPS_DIR_NAME: String = "voice_clips"
        const val SAMPLE_RATE_HZ: Int = 44_100
        const val BIT_RATE_BPS: Int = 96_000
        const val CHANNELS: Int = 1
    }
}
