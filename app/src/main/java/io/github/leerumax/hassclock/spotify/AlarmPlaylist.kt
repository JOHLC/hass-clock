package io.github.leerumax.hassclock.spotify

import android.content.Context
import android.util.Log
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.SpotifyConfig
import java.util.concurrent.Executors

/** Local metadata only. Never make a network request from the ringing service. */
internal object AlarmPlaylist {
    private const val DAY = 86_400_000L
    private val worker = Executors.newSingleThreadExecutor()
    private fun prefs(app: Context) = app.getSharedPreferences("alarm_playlist", Context.MODE_PRIVATE)

    @Synchronized fun clear(app: Context) = prefs(app).edit().clear().apply()

    fun prepare(app: Context, playlist: String, config: SpotifyConfig, done: () -> Unit) {
        val store = ClockStore.get(app)
        worker.execute {
            try {
                if (store.current.spotifyConfig != config || !AlarmRemote.enabled(app, config)) return@execute
                var active = config
                val tracks = SpotifyClient.alarmTracks(playlist, config) { updated ->
                    store.updateSpotifyConfig { if (it == config) updated else it }
                    active = updated
                }
                synchronized(this) {
                    if (tracks != null && store.current.spotifyConfig == active && AlarmRemote.enabled(app, active)) {
                        prefs(app).edit().putStringSet(playlist, tracks.toSet())
                            .putLong("time:$playlist", System.currentTimeMillis()).apply()
                    }
                }
                Log.i("HassClockRemote", "Playlist candidates=${tracks?.size ?: -1}")
            } catch (e: Exception) {
                Log.w("HassClockRemote", "Playlist preparation failed: ${e.javaClass.simpleName}")
            } finally {
                done()
            }
        }
    }

    fun candidates(app: Context, playlist: String): Set<String> {
        val data = prefs(app)
        val age = System.currentTimeMillis() - data.getLong("time:$playlist", 0)
        return if (age in 0..DAY) data.getStringSet(playlist, null).orEmpty() else emptySet()
    }

    fun last(app: Context, playlist: String) = prefs(app).getString("last:$playlist", null)

    @Synchronized fun remember(app: Context, playlist: String, track: String) {
        if (AlarmRemote.enabled(app, ClockStore.get(app).current.spotifyConfig)) {
            prefs(app).edit().putString("last:$playlist", track).apply()
        }
    }

    fun choose(tracks: Set<String>, previous: String?): String? =
        (if (tracks.size > 1) tracks.filterNot { it == previous } else tracks).randomOrNull()
}
