package com.metrolist.android.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import com.metrolist.shared.youtube.playback.PlaybackEventKind
import com.metrolist.shared.youtube.playback.PlaybackEventLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Output gain used while another app (a notification, a call, a navigation prompt or another player) holds focus. */
internal const val CONTINUOUS_PLAYBACK_DUCK_GAIN = 0.2f

private const val DUCK_RAMP_MS = 350L
private const val DUCK_RAMP_STEPS = 10
private const val RECLAIM_POLL_MS = 5_000L

/**
 * Audio focus handling for "never stop" playback.
 *
 * Media3's own focus handling pauses on transient focus loss (incoming calls, voice assistants) and on permanent loss.
 * With this mode enabled the player is built without Media3 focus handling, and this class requests focus itself.
 * Every kind of focus loss lowers the output gain instead of pausing, and focus gain restores it. After a permanent
 * loss the class waits until no other app is playing media, then requests focus again so full volume returns.
 */
internal class ContinuousAudioFocus(
    context: Context,
    private val scope: CoroutineScope,
    private val ownActivePlayers: () -> Int,
    private val onGainChanged: (Float) -> Unit,
) {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var focusRequest: AudioFocusRequest? = null
    private var requested = false
    private var permanentlyLost = false
    private var currentGain = 1f
    private var rampJob: Job? = null
    private var reclaimJob: Job? = null

    private val listener =
        AudioManager.OnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    permanentlyLost = false
                    reclaimJob?.cancel()
                    rampTo(1f, "gain")
                }

                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                -> {
                    rampTo(CONTINUOUS_PLAYBACK_DUCK_GAIN, "transient_loss")
                }

                AudioManager.AUDIOFOCUS_LOSS -> {
                    permanentlyLost = true
                    rampTo(CONTINUOUS_PLAYBACK_DUCK_GAIN, "loss")
                    startReclaimWatch()
                }
            }
        }

    /** Requests focus for playback. Repeated calls while focus is held are ignored. */
    fun request() {
        if (audioManager == null) return
        if (requested && !permanentlyLost) return
        val result =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = focusRequest ?: buildFocusRequest().also { focusRequest = it }
                audioManager.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                audioManager.requestAudioFocus(listener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
            }
        requested = true
        if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            permanentlyLost = false
            reclaimJob?.cancel()
            rampTo(1f, "granted")
        } else {
            // Focus is unavailable (for example during a call): keep playing quietly until it is granted.
            rampTo(CONTINUOUS_PLAYBACK_DUCK_GAIN, "delayed")
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun buildFocusRequest(): AudioFocusRequest {
        val attributes =
            AudioAttributes
                .Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        return AudioFocusRequest
            .Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attributes)
            .setWillPauseWhenDucked(false)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(listener, mainHandler)
            .build()
    }

    /** Gives focus back, for example when the user pauses. */
    fun abandon() {
        reclaimJob?.cancel()
        permanentlyLost = false
        if (requested && audioManager != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                focusRequest?.let(audioManager::abandonAudioFocusRequest)
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(listener)
            }
        }
        requested = false
        rampJob?.cancel()
        setGain(1f)
    }

    fun release() {
        abandon()
    }

    private fun startReclaimWatch() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || audioManager == null) return
        reclaimJob?.cancel()
        reclaimJob =
            scope.launch {
                while (isActive && permanentlyLost) {
                    delay(RECLAIM_POLL_MS)
                    val activeMedia =
                        runCatching {
                            audioManager.activePlaybackConfigurations.count {
                                val usage = it.audioAttributes.usage
                                usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_GAME
                            }
                        }.getOrNull() ?: continue
                    val otherMedia = activeMedia - ownActivePlayers()
                    if (otherMedia <= 0) {
                        PlaybackEventLog.info(PlaybackEventKind.PLAYER, "Continuous playback reclaimed audio focus.")
                        requested = false
                        request()
                    }
                }
            }
    }

    private fun rampTo(
        target: Float,
        reason: String,
    ) {
        PlaybackEventLog.info(
            PlaybackEventKind.PLAYER,
            "Continuous playback focus changed.",
            details = mapOf("reason" to reason, "gain" to target.toString()),
        )
        rampJob?.cancel()
        val start = currentGain
        if (start == target) return
        rampJob =
            scope.launch {
                for (step in 1..DUCK_RAMP_STEPS) {
                    setGain(start + (target - start) * step / DUCK_RAMP_STEPS)
                    delay(DUCK_RAMP_MS / DUCK_RAMP_STEPS)
                }
            }
    }

    private fun setGain(value: Float) {
        currentGain = value.coerceIn(0f, 1f)
        onGainChanged(currentGain)
    }
}
