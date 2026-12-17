package com.voicecoach.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import com.voicecoach.core.state.MonotonicGeneration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Abstraction for offline spoken coaching cues with ducking and timed fallback support.
 */
interface CoachTtsSpeaker {
    fun setVolume(volume: Float)
    suspend fun speak(text: String, fallbackDurationMs: Long = 3_500L)
    fun stopImmediately()
    fun release()
}

/**
 * Offline Android [TextToSpeech] speaker guarded by [MonotonicGeneration] utterance tokens.
 * Gracefully falls back to cancellable timed progression when TTS is unavailable or errors.
 */
class AndroidCoachTtsSpeaker(
    private val appContext: Context,
) : CoachTtsSpeaker {

    private val lock = Any()
    private val utteranceGen = MonotonicGeneration(0L)
    private val initDeferred = CompletableDeferred<Boolean>()

    @Volatile
    private var currentVolume: Float = 1.0f

    @Volatile
    private var tts: TextToSpeech? = null

    @Volatile
    private var activeUtteranceId: String? = null

    @Volatile
    private var activeUtteranceDone: CompletableDeferred<Unit>? = null

    @Volatile
    private var released: Boolean = false

    @Volatile
    private var initStarted: Boolean = false

    override fun setVolume(volume: Float) {
        if (!volume.isFinite()) return
        currentVolume = volume.coerceIn(0.0f, 1.0f)
    }

    override suspend fun speak(text: String, fallbackDurationMs: Long) {
        val safeText = text.trim()
        if (released || safeText.isEmpty()) return

        val token: Long
        val supersededSignal: CompletableDeferred<Unit>?
        val engineToStop: TextToSpeech?
        synchronized(lock) {
            if (released) return
            token = utteranceGen.next()
            supersededSignal = activeUtteranceDone
            activeUtteranceId = null
            activeUtteranceDone = null
            engineToStop = if (supersededSignal != null) tts else null
        }
        supersededSignal?.complete(Unit)
        if (engineToStop != null) {
            runCatching { engineToStop.stop() }
        }

        ensureInitialized()

        val initStopSignal = CompletableDeferred<Unit>()
        val initId = "vc_init_$token"
        val ready = if (initDeferred.isCompleted) {
            initDeferred.await()
        } else {
            val installed = synchronized(lock) {
                installActiveSignalLocked(initId, initStopSignal, token)
            }
            if (!installed) {
                return
            }
            try {
                withTimeoutOrNull(INIT_TIMEOUT_MS) {
                    select<Boolean> {
                        initDeferred.onAwait { it }
                        initStopSignal.onAwait { false }
                    }
                } == true
            } finally {
                clearUtteranceIfMatches(initId, initStopSignal)
            }
        }
        if (released || !utteranceGen.isCurrent(token)) {
            return
        }
        if (!ready) {
            delayFallback(token, fallbackDurationMs)
            return
        }

        val engine = synchronized(lock) { tts }
        if (engine == null) {
            delayFallback(token, fallbackDurationMs)
            return
        }

        val utteranceId = "vc_tts_$token"
        val doneSignal = CompletableDeferred<Unit>()
        val installed = synchronized(lock) {
            installActiveSignalLocked(utteranceId, doneSignal, token)
        }
        if (!installed) {
            return
        }

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, currentVolume)
        }

        val queuedResult = runCatching {
            engine.speak(safeText, TextToSpeech.QUEUE_FLUSH, params, utteranceId)
        }.getOrDefault(TextToSpeech.ERROR)

        if (queuedResult != TextToSpeech.SUCCESS) {
            clearUtteranceIfMatches(utteranceId, doneSignal)
            if (!released && utteranceGen.isCurrent(token)) {
                delayFallback(token, fallbackDurationMs)
            }
            return
        }

        try {
            val maxWaitMs = (fallbackDurationMs.coerceAtLeast(1_000L) * 4L).coerceAtMost(25_000L)
            withTimeoutOrNull(maxWaitMs) {
                doneSignal.await()
            }
        } catch (ce: CancellationException) {
            if (utteranceGen.isCurrent(token)) {
                runCatching { engine.stop() }
            }
            clearUtteranceIfMatches(utteranceId, doneSignal)
            throw ce
        } finally {
            clearUtteranceIfMatches(utteranceId, doneSignal)
        }
    }

    override fun stopImmediately() {
        val pending: CompletableDeferred<Unit>?
        val engine: TextToSpeech?
        synchronized(lock) {
            utteranceGen.next()
            activeUtteranceId = null
            pending = activeUtteranceDone
            activeUtteranceDone = null
            engine = tts
        }
        pending?.complete(Unit)
        runCatching { engine?.stop() }
    }

    override fun release() {
        released = true
        stopImmediately()
        val toShutdown: TextToSpeech?
        synchronized(lock) {
            toShutdown = tts
            tts = null
        }
        if (toShutdown != null) {
            runCatching { toShutdown.shutdown() }
        }
        initDeferred.complete(false)
    }

    private fun ensureInitialized() {
        if (initStarted || released) return
        synchronized(lock) {
            if (initStarted || released) return
            initStarted = true

            var pendingInitSuccess: Boolean? = null
            val created = runCatching {
                TextToSpeech(appContext) { status ->
                    val success = status == TextToSpeech.SUCCESS && !released
                    synchronized(lock) {
                        val engine = tts
                        if (!success) {
                            initDeferred.complete(false)
                        } else if (engine != null) {
                            configureAudioAttributes(engine)
                            initDeferred.complete(true)
                        } else {
                            // Synchronous OnInitListener inside constructor: defer completion
                            // until listener registration and tts assignment finish below.
                            pendingInitSuccess = true
                        }
                    }
                }
            }.getOrNull()

            if (created == null) {
                initDeferred.complete(false)
                return
            }

            runCatching {
                created.setOnUtteranceProgressListener(
                    object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) = Unit

                        override fun onDone(utteranceId: String?) {
                            completeUtterance(utteranceId)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            completeUtterance(utteranceId)
                        }

                        override fun onError(utteranceId: String?, errorCode: Int) {
                            completeUtterance(utteranceId)
                        }

                        override fun onStop(utteranceId: String?, interrupted: Boolean) {
                            completeUtterance(utteranceId)
                        }
                    },
                )
            }
            tts = created
            if (pendingInitSuccess == true && !released) {
                configureAudioAttributes(created)
                initDeferred.complete(true)
            }
        }
    }

    private fun configureAudioAttributes(engine: TextToSpeech) {
        runCatching {
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
        }
    }

    private fun installActiveSignalLocked(
        id: String,
        signal: CompletableDeferred<Unit>,
        token: Long,
    ): Boolean {
        if (released || !utteranceGen.isCurrent(token)) {
            return false
        }
        val previous = activeUtteranceDone
        if (previous != null && previous !== signal) {
            previous.complete(Unit)
        }
        activeUtteranceId = id
        activeUtteranceDone = signal
        return true
    }

    private fun completeUtterance(utteranceId: String?) {
        if (utteranceId == null) return
        synchronized(lock) {
            if (activeUtteranceId == utteranceId) {
                activeUtteranceDone?.complete(Unit)
                activeUtteranceId = null
                activeUtteranceDone = null
            }
        }
    }

    private fun clearUtteranceIfMatches(utteranceId: String, signal: CompletableDeferred<Unit>) {
        synchronized(lock) {
            if (activeUtteranceId == utteranceId && activeUtteranceDone === signal) {
                activeUtteranceId = null
                activeUtteranceDone = null
            }
        }
        signal.complete(Unit)
    }

    private suspend fun delayFallback(token: Long, fallbackDurationMs: Long) {
        val safeDelay = fallbackDurationMs.coerceIn(0L, 12_000L)
        if (safeDelay <= 0L) return
        val fallbackSignal = CompletableDeferred<Unit>()
        val fallbackId = "vc_fallback_$token"
        val installed = synchronized(lock) {
            installActiveSignalLocked(fallbackId, fallbackSignal, token)
        }
        if (!installed) return
        try {
            withTimeoutOrNull(safeDelay) {
                fallbackSignal.await()
            }
        } finally {
            clearUtteranceIfMatches(fallbackId, fallbackSignal)
        }
    }

    private companion object {
        const val INIT_TIMEOUT_MS: Long = 1_500L
    }
}
