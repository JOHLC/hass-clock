package io.github.leerumax.hassclock.spotify

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.spotify.android.appremote.api.ConnectionParams
import com.spotify.android.appremote.api.Connector
import com.spotify.android.appremote.api.SpotifyAppRemote
import io.github.leerumax.hassclock.model.SpotifyConfig

/** Authorization UI is only permitted by the explicit Settings button. */
internal object AlarmRemote {
    private const val TAG = "HassClockRemote"
    private const val CLIENT = "authorized_client"

    private fun prefs(context: Context) =
        context.getSharedPreferences("alarm_remote", Context.MODE_PRIVATE)

    fun enabled(context: Context, config: SpotifyConfig): Boolean =
        config.isConnected && prefs(context).getString(CLIENT, null) == config.clientId

    fun disable(context: Context) {
        prefs(context).edit().remove(CLIENT).apply()
        AlarmPlaylist.clear(context)
    }

    fun authorize(context: Context, client: String, done: (Boolean) -> Unit) {
        connect(context, client, interactive = true) { remote ->
            if (remote != null) {
                disconnect(remote)
                prefs(context).edit().putString(CLIENT, client).apply()
            }
            done(remote != null)
        }
    }

    fun disconnect(remote: SpotifyAppRemote) {
        runCatching { SpotifyAppRemote.disconnect(remote) }
            .onFailure { Log.w(TAG, "Remote disconnect failed") }
    }

    // Single completion on the main looper. A connection arriving after timeout must
    // never start playback or survive the receiver that requested it.
    fun connect(
        context: Context,
        client: String,
        interactive: Boolean = false,
        done: (SpotifyAppRemote?) -> Unit,
    ) {
        val main = Handler(Looper.getMainLooper())
        var completed = false
        lateinit var timeout: Runnable
        fun finish(remote: SpotifyAppRemote?) {
            if (completed) {
                if (remote != null) disconnect(remote)
                return
            }
            completed = true
            main.removeCallbacks(timeout)
            done(remote)
        }
        timeout = Runnable { finish(null) }
        main.postDelayed(timeout, if (interactive) 90_000L else 5_000L)
        runCatching {
            val params = ConnectionParams.Builder(client)
                .setRedirectUri(SpotifyClient.REDIRECT_URI)
                .showAuthView(interactive)
                .build()
            SpotifyAppRemote.connect(context.applicationContext, params, object : Connector.ConnectionListener {
                override fun onConnected(remote: SpotifyAppRemote) {
                    main.post { finish(remote) }
                }
                override fun onFailure(error: Throwable) {
                    Log.w(TAG, "Connection failed: ${error.javaClass.simpleName}")
                    main.post { finish(null) }
                }
            })
        }.onFailure {
            Log.w(TAG, "Cannot start connection: ${it.javaClass.simpleName}")
            finish(null)
        }
    }
}
