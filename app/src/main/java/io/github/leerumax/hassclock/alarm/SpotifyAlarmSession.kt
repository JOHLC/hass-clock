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
import io.github.leerumax.hassclock.spotify.AlarmPlaylist

internal class AlarmStreamCheck(private val uri: String, private var lastGood: Long? = null) {
    var accepted = false
    var playing = false
    var track: String? = null
    var context: String? = null
    fun next(selection: String) = AlarmStreamCheck(selection, lastGood)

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
    private val shuffled = alarm.spotifyShuffle && uri.startsWith("spotify:playlist:")
    private val tracks = if (shuffled) AlarmPlaylist.candidates(app, uri) else emptySet()
    private var expected = if (shuffled) AlarmPlaylist.choose(tracks, AlarmPlaylist.last(app, uri)) ?: uri else uri
    private var check = AlarmStreamCheck(expected)
    private var remembered = false
    private var advance: Runnable? = null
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
                    if (expected != uri && check.track == expected) {
                        advance?.let { main.removeCallbacks(it) }
                        val remaining = (state.track?.duration ?: 0L) - state.playbackPosition
                        if (check.playing && remaining > 0) {
                            val current = expected
                            // Continue with another playlist track without changing Spotify's queue.
                            advance = Runnable {
                                if (!closed && check.playing && check.track == current && expected == current) {
                                    request(sdk, AlarmPlaylist.choose(tracks, current) ?: uri)
                                }
                            }.also { main.postDelayed(it, (remaining - 250L).coerceAtLeast(250L)) }
                        }
                    }
                }
            }
        }
        adjustLevel(0L)
        requested = true
        request(sdk, expected)
    }

    private fun request(sdk: SpotifyAppRemote, selection: String) {
        val player = sdk.playerApi
        expected = selection
        val attempt = check.next(selection)
        check = attempt
        Log.i(TAG, "Requesting Spotify alarm stream")
        val call = runCatching { player.play(selection, PlayerApi.StreamType.ALARM) }.getOrElse {
            Log.w(TAG, "Alarm stream request failed")
            if (selection != uri) request(sdk, uri)
            return
        }
        call.setResultCallback {
            main.post {
                if (!closed && check === attempt) {
                    check.accepted = true
                    if (selection == uri && alarm.spotifyShuffle) runCatching { player.setShuffle(true) }
                }
            }
        }.setErrorCallback { error ->
            Log.w(TAG, "Alarm stream rejected: ${error.javaClass.simpleName}")
            main.post {
                if (!closed && check === attempt && selection != uri) request(sdk, uri)
            }
        }
    }

    private fun adjustLevel(elapsed: Long) {
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
        val target = (max * alarm.volumePercent / 100).coerceAtLeast(1)
        val level = alarmFadeLevel(target, alarm.fadeInSeconds, elapsed, max)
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
        if (!remembered && shuffled && alarmAudio && check.playing && check.accepted &&
            (check.track == expected || check.context == expected)) {
            check.track?.takeIf { it.startsWith("spotify:track:") }?.let {
                AlarmPlaylist.remember(app, uri, it)
                remembered = true
            }
        }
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

internal fun alarmFadeLevel(target: Int, seconds: Int, elapsedMs: Long, max: Int = 7): Int {
    val duration = seconds * 1000L
    if (duration <= 0 || elapsedMs >= duration) return target
    val initial = minOf((max * 3 / 7).coerceAtLeast(1), target)
    return initial + ((target - initial) * elapsedMs / duration).toInt()
}
