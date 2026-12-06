package com.metrolist.android.playback

import androidx.media3.common.Player

internal const val PLAYBACK_GUARDIAN_INTERVAL_MS = 2_000L
private const val IDLE_STUCK_MS = 6_000L
private const val BUFFERING_STUCK_MS = 30_000L
private const val ATTEMPT_WINDOW_MS = 60_000L
private const val MAX_ATTEMPTS_PER_WINDOW = 4

internal enum class PlaybackGuardianAction {
    NONE,

    /** The player was paused by the system after a long suppression while the user wants playback. */
    RESUME,

    /** The player wants to play but has been stuck idle or buffering; hand it to the stream recovery path. */
    RECOVER,
}

internal data class PlaybackGuardianSnapshot(
    val playWhenReady: Boolean,
    val playbackState: Int,
    val hasResource: Boolean,
    val externallyControlled: Boolean,
)

/**
 * Keeps playback going when the user has asked for it.
 *
 * The user's intent is taken only from play/pause changes made by the app or a remote controller
 * ([Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST] and [Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE]).
 * Pauses after a long suppression are undone, and playback stuck idle or buffering is handed to stream recovery.
 * Unplugged headphones ([Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY]) and the end of the queue are
 * respected. Attempts are rate limited so a broken stream cannot cause a tight loop.
 */
internal class PlaybackGuardian {
    var intendedPlaying = false
        private set
    private var lastPauseReason = 0
    private var stuckSinceMs = 0L
    private var stuckState = Player.STATE_READY
    private val attempts = ArrayDeque<Long>()

    fun onPlayWhenReadyChanged(
        playWhenReady: Boolean,
        reason: Int,
    ) {
        when (reason) {
            Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST,
            Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE,
            -> {
                intendedPlaying = playWhenReady
            }

            Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY,
            Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM,
            -> {
                if (!playWhenReady) intendedPlaying = false
            }
        }
        lastPauseReason = if (playWhenReady) 0 else reason
    }

    fun check(
        snapshot: PlaybackGuardianSnapshot,
        nowMs: Long,
    ): PlaybackGuardianAction {
        if (snapshot.externallyControlled || !intendedPlaying) {
            stuckSinceMs = 0L
            return PlaybackGuardianAction.NONE
        }
        if (!snapshot.playWhenReady) {
            stuckSinceMs = 0L
            // Focus-loss pauses come from Media3 only when "never stop playback" is off; Media3 resumes those itself.
            val systemPause = lastPauseReason == Player.PLAY_WHEN_READY_CHANGE_REASON_SUPPRESSED_TOO_LONG
            return if (systemPause && allowAttempt(nowMs)) PlaybackGuardianAction.RESUME else PlaybackGuardianAction.NONE
        }
        val limitMs =
            when {
                snapshot.playbackState == Player.STATE_IDLE && snapshot.hasResource -> {
                    IDLE_STUCK_MS
                }

                snapshot.playbackState == Player.STATE_BUFFERING -> {
                    BUFFERING_STUCK_MS
                }

                else -> {
                    stuckSinceMs = 0L
                    return PlaybackGuardianAction.NONE
                }
            }
        if (stuckSinceMs == 0L || stuckState != snapshot.playbackState) {
            stuckSinceMs = nowMs
            stuckState = snapshot.playbackState
            return PlaybackGuardianAction.NONE
        }
        if (nowMs - stuckSinceMs < limitMs || !allowAttempt(nowMs)) return PlaybackGuardianAction.NONE
        stuckSinceMs = nowMs
        return PlaybackGuardianAction.RECOVER
    }

    private fun allowAttempt(nowMs: Long): Boolean {
        while (attempts.isNotEmpty() && nowMs - attempts.first() > ATTEMPT_WINDOW_MS) {
            attempts.removeFirst()
        }
        if (attempts.size >= MAX_ATTEMPTS_PER_WINDOW) return false
        attempts.addLast(nowMs)
        return true
    }
}
