package io.github.leerumax.hassclock.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.ClockMath
import io.github.leerumax.hassclock.model.SoundSource
import io.github.leerumax.hassclock.model.SpeakerType
import io.github.leerumax.hassclock.spotify.AlarmRemote
import io.github.leerumax.hassclock.spotify.AlarmPlaylist

internal object PreparationWindow {
    const val LEAD_MS = 35_000L

    fun eligible(alarm: Alarm, snooze: Boolean) =
        (alarm.enabled || snooze) && alarm.speakerType == SpeakerType.PHONE &&
            alarm.soundSource == SoundSource.SPOTIFY && alarm.spotifyUri.isNotBlank()

    fun inTime(remainingMs: Long) = remainingMs in 6_000L..LEAD_MS + 1_000L
}

/** A separate, private, best-effort wakeup. Never starts an activity, player or notification. */
class SpotifyPreparation : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val store = ClockStore.get(app)
        val alarm = store.findAlarm(intent.data?.lastPathSegment ?: return) ?: return
        val config = store.current.spotifyConfig
        if (!PreparationWindow.eligible(alarm, intent.getBooleanExtra("snooze", false)) ||
            !PreparationWindow.inTime(intent.getLongExtra("ring", 0L) - System.currentTimeMillis()) ||
            !AlarmRemote.enabled(app, config)) return

        val pending = goAsync()
        val playlist = ClockMath.toSpotifyAppUri(alarm.spotifyUri)
        val prepareTracks = alarm.spotifyShuffle && playlist.startsWith("spotify:playlist:")
        val main = Handler(Looper.getMainLooper())
        var remaining = if (prepareTracks) 2 else 1
        // Bound the receiver lifetime even when the token or metadata request stalls.
        val timeout = Runnable {
            if (remaining > 0) {
                remaining = 0
                pending.finish()
            }
        }
        main.postDelayed(timeout, 8_000L)
        fun complete() {
            if (remaining > 0 && --remaining == 0) {
                main.removeCallbacks(timeout)
                pending.finish()
            }
        }
        if (prepareTracks) AlarmPlaylist.prepare(app, playlist, config) { main.post { complete() } }
        // Warm the local Spotify service, then release it. Do not pin a background
        // connection or rely on either process surviving until the actual alarm.
        AlarmRemote.connect(app, config.clientId) { remote ->
            try {
                Log.i("HassClockRemote", "Silent preparation connected=${remote != null}")
                if (remote != null) AlarmRemote.disconnect(remote)
            } finally {
                complete()
            }
        }
    }

    companion object {
        private fun intent(context: Context, id: String, snooze: Boolean) =
            Intent(context, SpotifyPreparation::class.java).setData(
                Uri.Builder().scheme("hassclock").authority(if (snooze) "snooze" else "alarm")
                    .appendPath(id).build()
            )

        fun cancel(context: Context, am: AlarmManager, id: String, snooze: Boolean) {
            val pending = PendingIntent.getBroadcast(context, 0, intent(context, id, snooze),
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE)
            if (pending != null) am.cancel(pending)
        }

        fun schedule(context: Context, am: AlarmManager, alarm: Alarm, ring: Long, snooze: Boolean) {
            if (!PreparationWindow.eligible(alarm, snooze) ||
                !AlarmRemote.enabled(context, ClockStore.get(context).current.spotifyConfig)) return
            val at = ring - PreparationWindow.LEAD_MS
            if (at <= System.currentTimeMillis()) return
            runCatching {
                val request = intent(context, alarm.id, snooze).putExtra("ring", ring).putExtra("snooze", snooze)
                val pending = PendingIntent.getBroadcast(context, 0, request,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            }.onFailure { Log.w("HassClockRemote", "Preparation unavailable, alarm still scheduled") }
        }
    }
}
