package io.github.leerumax.hassclock.alarm

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.spotify.android.appremote.api.PlayerApi
import com.spotify.android.appremote.api.SpotifyAppRemote
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.spotify.AlarmRemote

internal class AlarmStreamCheck(private val uri: String) {
    var accepted = false
    var playing = false
    var track: String? = null
    var context: String? = null
    private var lastGood: Long? = null

    fun needsFallback(elapsed: Long, alarmAudio: Boolean): Boolean {
        if (accepted && playing && alarmAudio && (context == uri || track == uri)) lastGood = elapsed
        return elapsed >= 10_000L && elapsed - (lastGood ?: 0L) >= 4_000L
    }
}

/** One session per ring. Its callbacks never start a second playback provider. */
internal class SpotifyAlarmSession(
    private val app: Context,
    private val alarm: Alarm,
    private val uri: String,
    private val clientId: String,
    private val volume: RingVolume,
    private val fallback: () -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val audio = app.getSystemService(AudioManager::class.java)
    private val check = AlarmStreamCheck(uri)
    private val started = SystemClock.elapsedRealtime()
    private var remote: SpotifyAppRemote? = null
    private var closed = false
    private var requested = false
    private var lastLevel = -1

    fun start() {
        main.postDelayed(::monitor, 500L)
        connect(retry = true)
    }

    private fun connect(retry: Boolean) {
        AlarmRemote.connect(app, clientId) { sdk ->
            if (closed) {
                if (sdk != null) AlarmRemote.disconnect(sdk)
            } else if (sdk == null) {
                if (retry) main.postDelayed({ connect(false) }, 750L)
            } else {
                remote = sdk
                runCatching { play(sdk) }.onFailure { Log.w(TAG, "Alarm playback request failed") }
            }
        }
    }

    private fun play(sdk: SpotifyAppRemote) {
        val player = sdk.playerApi
        player.subscribeToPlayerContext().setEventCallback { context ->
            main.post { if (!closed) check.context = context.uri }
        }
        player.subscribeToPlayerState().setEventCallback { state ->
            main.post {
                if (!closed) {
                    check.playing = !state.isPaused
                    check.track = state.track?.uri
                }
            }
        }
        adjustLevel(0L)
        requested = true
        Log.i(TAG, "Requesting Spotify alarm stream")
        player.play(uri, PlayerApi.StreamType.ALARM).setResultCallback {
            main.post {
                if (!closed) {
                    check.accepted = true
                    if (alarm.spotifyShuffle) runCatching { player.setShuffle(true) }
                }
            }
        }.setErrorCallback { error ->
            Log.w(TAG, "Alarm stream rejected: ${error.javaClass.simpleName}")
        }
    }

    private fun adjustLevel(elapsed: Long) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val target = (max * alarm.volumePercent / 100).coerceAtLeast(1)
        val level = alarmFadeLevel(target, alarm.fadeInSeconds, elapsed)
        if (lastLevel != level) {
            runCatching { volume.set(level) }.onFailure { Log.w(TAG, "Cannot set alarm volume") }
            lastLevel = level
        }
    }

    private fun monitor() {
        if (closed) return
        val elapsed = SystemClock.elapsedRealtime() - started
        if (requested) adjustLevel(elapsed)
        // These are anonymized system playback attributes, not proof of audibility.
        val alarmAudio = runCatching {
            remote?.isConnected == true && !audio.isStreamMute(AudioManager.STREAM_ALARM) &&
                audio.activePlaybackConfigurations.any { it.audioAttributes.usage == AudioAttributes.USAGE_ALARM }
        }.getOrDefault(false)
        if (check.needsFallback(elapsed, alarmAudio)) {
            Log.w(TAG, "Spotify alarm unconfirmed: accepted=${check.accepted}, playing=${check.playing}, alarmAudio=$alarmAudio")
            stop()
            fallback()
        } else {
            main.postDelayed(::monitor, if (elapsed < 10_000L) 500L else 1_000L)
        }
    }

    fun stop() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        val sdk = remote ?: return
        remote = null
        if (requested && sdk.isConnected) {
            // Keep the transport alive briefly for the pause acknowledgement.
            var disconnected = false
            fun release() {
                if (!disconnected) {
                    disconnected = true
                    AlarmRemote.disconnect(sdk)
                }
            }
            main.postDelayed(::release, 1_000L)
            runCatching {
                sdk.playerApi.pause().setResultCallback { main.post { release() } }
                    .setErrorCallback { main.post { release() } }
            }.onFailure { release() }
        } else AlarmRemote.disconnect(sdk)
    }

    private companion object { const val TAG = "HassClockRemote" }
}

internal fun alarmFadeLevel(target: Int, seconds: Int, elapsedMs: Long): Int {
    val duration = seconds * 1000L
    if (duration <= 0 || elapsedMs >= duration) return target
    val initial = (target / 4).coerceAtLeast(1)
    return initial + ((target - initial) * elapsedMs / duration).toInt()
}
