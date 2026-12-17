package com.voicecoach.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import com.voicecoach.core.progress.VoiceCoachBackupCodec
import com.voicecoach.core.state.MonotonicGeneration
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

enum class ClipPlaybackSlot {
    NONE,
    BASELINE,
    CURRENT,
}

data class ClipPlaybackState(
    val activeSlot: ClipPlaybackSlot = ClipPlaybackSlot.NONE,
    val activePath: String? = null,
    val isPlaying: Boolean = false,
    val lastError: String? = null,
)

/**
 * Audio-out only local `.m4a` Voice Time Machine A/B clip player.
 */
interface VoiceTimeMachinePlayer {
    val state: StateFlow<ClipPlaybackState>
    suspend fun playClip(slot: ClipPlaybackSlot, relativePath: String?): Boolean
    suspend fun stop()
    fun stopImmediateNonBlocking()
    fun release()
}

internal interface MediaPlayerEngine {
    fun setDataSourceAndPrepare(path: String)
    fun start()
    fun setOnCompletionListener(listener: () -> Unit)
    fun setOnErrorListener(listener: () -> Unit)
    fun stopAndRelease()
}

private class AndroidMediaPlayerEngine : MediaPlayerEngine {
    private val player = MediaPlayer().apply {
        setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
    }

    override fun setDataSourceAndPrepare(path: String) {
        player.setDataSource(path)
        player.prepare()
    }

    override fun start() {
        player.start()
    }

    override fun setOnCompletionListener(listener: () -> Unit) {
        player.setOnCompletionListener { listener() }
    }

    override fun setOnErrorListener(listener: () -> Unit) {
        player.setOnErrorListener { _, _, _ ->
            listener()
            true
        }
    }

    override fun stopAndRelease() {
        runCatching {
            if (player.isPlaying) {
                player.stop()
            }
        }
        runCatching { player.reset() }
        runCatching { player.release() }
    }
}

/**
 * [MediaPlayer]-backed Voice Time Machine A/B player strictly confined to `filesDir`,
 * guarded by [Mutex] and [MonotonicGeneration] (`gen++`) so rapid A/B toggles and stale
 * completion callbacks never corrupt playback state or leak media resources.
 */
class MediaPlayerVoiceTimeMachinePlayer internal constructor(
    private val filesDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val engineFactory: () -> MediaPlayerEngine,
) : VoiceTimeMachinePlayer {

    constructor(
        appContext: Context,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        filesDir = appContext.filesDir,
        ioDispatcher = ioDispatcher,
        engineFactory = { AndroidMediaPlayerEngine() },
    )

    private val playerMutex = Mutex()
    private val playGen = MonotonicGeneration(0L)
    private val callbackScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private var activeEngine: MediaPlayerEngine? = null

    @Volatile
    private var released: Boolean = false

    private val _state = MutableStateFlow(ClipPlaybackState())
    override val state: StateFlow<ClipPlaybackState> = _state.asStateFlow()

    override suspend fun playClip(slot: ClipPlaybackSlot, relativePath: String?): Boolean {
        if (released || slot == ClipPlaybackSlot.NONE) {
            return false
        }
        val token = playGen.next()
        return withContext(ioDispatcher) {
            playerMutex.withLock {
                stopAndReleaseActiveLocked()

                if (released || !playGen.isCurrent(token)) {
                    return@withLock false
                }

                val targetFile = resolveConfinedClipFile(relativePath)
                if (targetFile == null) {
                    if (playGen.isCurrent(token)) {
                        _state.value = ClipPlaybackState(
                            activeSlot = ClipPlaybackSlot.NONE,
                            activePath = null,
                            isPlaying = false,
                            lastError = "Clip file unavailable",
                        )
                    }
                    return@withLock false
                }

                val engine = runCatching { engineFactory() }.getOrNull() ?: run {
                    if (playGen.isCurrent(token)) {
                        _state.value = ClipPlaybackState(
                            activeSlot = ClipPlaybackSlot.NONE,
                            activePath = null,
                            isPlaying = false,
                            lastError = "Audio player unavailable",
                        )
                    }
                    return@withLock false
                }

                engine.setOnCompletionListener {
                    callbackScope.launch {
                        playerMutex.withLock {
                            if (playGen.isCurrent(token)) {
                                stopAndReleaseActiveLocked()
                                _state.value = ClipPlaybackState()
                            }
                        }
                    }
                }
                engine.setOnErrorListener {
                    callbackScope.launch {
                        playerMutex.withLock {
                            if (playGen.isCurrent(token)) {
                                stopAndReleaseActiveLocked()
                                _state.value = ClipPlaybackState(lastError = "Clip playback error")
                            }
                        }
                    }
                }

                val started = runCatching {
                    engine.setDataSourceAndPrepare(targetFile.absolutePath)
                    engine.start()
                }.isSuccess

                if (!started || released || !playGen.isCurrent(token)) {
                    runCatching { engine.stopAndRelease() }
                    if (playGen.isCurrent(token)) {
                        _state.value = ClipPlaybackState(
                            lastError = if (started) null else "Unable to play clip",
                        )
                    }
                    return@withLock false
                }

                activeEngine = engine
                _state.value = ClipPlaybackState(
                    activeSlot = slot,
                    activePath = relativePath,
                    isPlaying = true,
                    lastError = null,
                )
                true
            }
        }
    }

    override suspend fun stop() {
        playGen.next()
        withContext(ioDispatcher) {
            playerMutex.withLock {
                stopAndReleaseActiveLocked()
                _state.value = ClipPlaybackState()
            }
        }
    }

    override fun stopImmediateNonBlocking() {
        val stopToken = playGen.next()
        _state.value = ClipPlaybackState()
        callbackScope.launch {
            playerMutex.withLock {
                if (playGen.isCurrent(stopToken)) {
                    stopAndReleaseActiveLocked()
                }
            }
        }
    }

    override fun release() {
        released = true
        stopImmediateNonBlocking()
    }

    internal fun resolveConfinedClipFile(relativePath: String?): File? {
        val safeRelative = VoiceCoachBackupCodec.sanitizeClipRelativePath(relativePath) ?: return null
        return runCatching {
            val rootCanonical = filesDir.canonicalFile
            val targetCanonical = File(rootCanonical, safeRelative).canonicalFile
            val rootPath = rootCanonical.path
            val targetPath = targetCanonical.path
            val prefix = if (rootPath.endsWith(File.separator)) rootPath else "$rootPath${File.separator}"
            if (!targetPath.startsWith(prefix)) {
                null
            } else if (!targetCanonical.exists() || !targetCanonical.isFile || targetCanonical.length() <= 0L) {
                null
            } else {
                targetCanonical
            }
        }.getOrNull()
    }

    private fun stopAndReleaseActiveLocked() {
        val current = activeEngine ?: return
        activeEngine = null
        runCatching { current.stopAndRelease() }
    }
}
