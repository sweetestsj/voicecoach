package com.voicecoach.app.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * Callbacks invoked when Android AudioFocus changes during Drive Mode playback.
 */
interface DriveAudioFocusListener {
    fun onDuckVolumeChanged(volume: Float)
    fun onTransientFocusLossPause()
    fun onTransientFocusRegainedResume()
    fun onPermanentFocusLossPause()
}

interface DriveAudioFocusController {
    fun requestFocus(): Boolean
    fun abandonFocus()
    fun onAudioFocusChange(focusChange: Int)
}

/**
 * API 26+ [AudioFocusRequest] controller for Drive Mode `USAGE_MEDIA` playback.
 * Handles ducking (navigation cues), transient pauses (phone calls), and permanent focus loss.
 */
class AndroidDriveAudioFocusController(
    private val appContext: Context,
    private val listener: DriveAudioFocusListener,
) : DriveAudioFocusController {

    private val lock = Any()
    private val audioManager: AudioManager? by lazy {
        runCatching {
            appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        }.getOrNull()
    }

    private var activeFocusRequest: AudioFocusRequest? = null

    override fun requestFocus(): Boolean {
        val manager = audioManager ?: return false
        return synchronized(lock) {
            val existing = activeFocusRequest
            if (existing != null) {
                return@synchronized true
            }
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setAcceptsDelayedFocusGain(false)
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener { focusChange ->
                    onAudioFocusChange(focusChange)
                }
                .build()
            val result = runCatching {
                manager.requestAudioFocus(request)
            }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                activeFocusRequest = request
                listener.onDuckVolumeChanged(FULL_VOLUME)
                true
            } else {
                false
            }
        }
    }

    override fun abandonFocus() {
        val manager = audioManager ?: return
        val toAbandon: AudioFocusRequest? = synchronized(lock) {
            activeFocusRequest.also { activeFocusRequest = null }
        }
        if (toAbandon != null) {
            runCatching { manager.abandonAudioFocusRequest(toAbandon) }
        }
        listener.onDuckVolumeChanged(FULL_VOLUME)
    }

    override fun onAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                listener.onDuckVolumeChanged(FULL_VOLUME)
                listener.onTransientFocusRegainedResume()
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                listener.onDuckVolumeChanged(DUCKED_VOLUME)
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                listener.onTransientFocusLossPause()
            }

            AudioManager.AUDIOFOCUS_LOSS -> {
                listener.onDuckVolumeChanged(FULL_VOLUME)
                listener.onPermanentFocusLossPause()
                abandonFocus()
            }
        }
    }

    companion object {
        const val FULL_VOLUME: Float = 1.0f
        const val DUCKED_VOLUME: Float = 0.25f
    }
}
