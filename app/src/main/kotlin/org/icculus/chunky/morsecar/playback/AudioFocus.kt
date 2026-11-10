package org.icculus.chunky.morsecar.playback

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/**
 * Audio focus for the Morse player. Pauses on every kind of loss, including
 * "may duck": Morse is hard to copy at reduced volume under a navigation prompt.
 */
class AudioFocus(context: Context, private val listener: Listener) {
    interface Listener {
        /** [transient] losses (calls, navigation prompts) are followed by [onFocusRegained]. */
        fun onFocusLost(transient: Boolean)
        fun onFocusRegained()
    }

    private val audioManager = context.getSystemService(AudioManager::class.java)
    private var hasFocus = false
    /** Whether a focus request is still live, so a later gain is really ours. */
    private var outstanding = false

    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(WordAudioEngine.AUDIO_ATTRIBUTES)
        .setWillPauseWhenDucked(true)
        .setOnAudioFocusChangeListener(::onChange, Handler(Looper.getMainLooper()))
        .build()

    /** Returns whether playback may start. */
    fun request(): Boolean {
        if (hasFocus) return true
        outstanding = true
        hasFocus = audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasFocus
    }

    fun abandon() {
        if (!hasFocus && !outstanding) return
        audioManager.abandonAudioFocusRequest(request)
        outstanding = false
        hasFocus = false
    }

    private fun onChange(change: Int) {
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> {
                // Only ours to take back if the request is still outstanding; after
                // a permanent loss we abandoned it, and claiming focus we don't hold
                // would let playback start unfocused.
                if (!outstanding) return
                hasFocus = true
                listener.onFocusRegained()
            }
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasFocus = false
                outstanding = false
                audioManager.abandonAudioFocusRequest(request)
                listener.onFocusLost(transient = false)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Not ours until regained, so a play pressed meanwhile asks again (and is refused during a call).
                hasFocus = false
                listener.onFocusLost(transient = true)
            }
        }
    }
}
