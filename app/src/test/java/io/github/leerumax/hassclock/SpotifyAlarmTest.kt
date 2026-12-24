package io.github.leerumax.hassclock

import io.github.leerumax.hassclock.alarm.AlarmStreamCheck
import io.github.leerumax.hassclock.alarm.PreparationWindow
import io.github.leerumax.hassclock.alarm.alarmFadeLevel
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.SoundSource
import io.github.leerumax.hassclock.model.SpeakerType
import io.github.leerumax.hassclock.spotify.AlarmPlaylist
import io.github.leerumax.hassclock.spotify.SpotifyClient
import org.junit.Assert.*
import org.junit.Test

class SpotifyAlarmTest {
    private val playlist = "spotify:playlist:test"
    private val alarm = Alarm(soundSource = SoundSource.SPOTIFY, spotifyUri = playlist)
    private fun confirmed() = AlarmStreamCheck(playlist).apply {
        accepted = true
        playing = true
        context = playlist
    }

    @Test fun preparationOnlyForPhoneSpotify() {
        assertTrue(PreparationWindow.eligible(alarm, false))
        assertFalse(PreparationWindow.eligible(alarm.copy(soundSource = SoundSource.SYSTEM_ALARM), false))
        assertFalse(PreparationWindow.eligible(alarm.copy(spotifyUri = ""), false))
        assertFalse(PreparationWindow.eligible(alarm.copy(speakerType = SpeakerType.SPOTIFY_CONNECT), false))
    }

    @Test fun disabledOneShotCanStillHaveASnooze() {
        val disabled = alarm.copy(enabled = false)
        assertFalse(PreparationWindow.eligible(disabled, false))
        assertTrue(PreparationWindow.eligible(disabled, true))
    }

    @Test fun lateOrStaleWakeupsDoNothing() {
        assertTrue(PreparationWindow.inTime(35_000))
        assertFalse(PreparationWindow.inTime(5_000))
        assertFalse(PreparationWindow.inTime(-100))
        assertFalse(PreparationWindow.inTime(60_000))
    }

    @Test fun sdkSuccessAndMediaPlaybackDoNotProveAlarmPlayback() {
        val check = confirmed()
        assertFalse(check.needsFallback(9_999, false))
        assertTrue(check.needsFallback(10_000, false))
    }

    @Test fun boundedTimeoutWhenSpotifyNeverConnects() {
        val check = AlarmStreamCheck(playlist)
        assertFalse(check.needsFallback(500, true))
        assertTrue(check.needsFallback(10_501, true))
    }

    @Test fun wrongPlaylistOrPausedStateFails() {
        assertTrue(confirmed().apply { context = "other" }.needsFallback(10_000, true))
        assertTrue(confirmed().apply { playing = false }.needsFallback(10_000, true))
        assertTrue(confirmed().apply { accepted = false }.needsFallback(10_000, true))
    }

    @Test fun acceptsExpectedTrackAndPlaylist() {
        assertFalse(confirmed().needsFallback(10_100, true))
        val track = AlarmStreamCheck("spotify:track:test").apply {
            accepted = true
            playing = true
            track = "spotify:track:test"
        }
        assertFalse(track.needsFallback(10_000, true))
    }

    @Test fun trackGapDoesNotTriggerRingtoneButSustainedLossDoes() {
        val check = confirmed()
        assertFalse(check.needsFallback(9_000, true))
        assertFalse(check.needsFallback(10_000, false))
        assertFalse(check.needsFallback(11_000, true))
        assertFalse(check.needsFallback(14_000, false))
        assertTrue(check.needsFallback(15_000, false))
    }

    @Test fun fadeNeverStartsAtZeroAndStopsAtTarget() {
        assertEquals(3, alarmFadeLevel(7, 30, 0))
        assertEquals(5, alarmFadeLevel(7, 30, 15_000))
        assertEquals(7, alarmFadeLevel(7, 30, 31_000))
        assertEquals(3, alarmFadeLevel(3, 0, 0))
        assertEquals(1, alarmFadeLevel(1, 30, 500))
    }

    @Test fun wakePresetReachesMaximumInTenSeconds() {
        val preset = alarm.withSpotifyWakePreset()
        assertEquals(alarm.copy(volumePercent = 100, fadeInSeconds = 10, spotifyShuffle = true), preset)
        val target = 7 * preset.volumePercent / 100
        assertEquals(listOf(3, 3, 4, 5, 6, 6, 7, 7),
            listOf(0L, 2499L, 2500L, 5000L, 7500L, 9999L, 10000L, 11000L)
                .map { alarmFadeLevel(target, preset.fadeInSeconds, it) })
    }

    @Test fun existingFifteenSecondFadeStillWorks() {
        val target = 7 * 86 / 100
        assertEquals(listOf(3, 3, 4, 5, 6, 6),
            listOf(0L, 4999L, 5000L, 10000L, 15000L, 16000L).map { alarmFadeLevel(target, 15, it) })
    }

    @Test fun choosesAnotherTrackWhenAvailable() {
        assertNull(AlarmPlaylist.choose(emptySet(), null))
        assertEquals("one", AlarmPlaylist.choose(setOf("one"), "one"))
        assertEquals("two", AlarmPlaylist.choose(setOf("one", "two"), "one"))
        assertTrue(AlarmPlaylist.choose(setOf("one", "two"), null) in setOf("one", "two"))
    }

    @Test fun filtersUnusableAndDuplicatePlaylistEntries() {
        val a = "spotify:track:" + "a".repeat(22)
        val b = "spotify:track:" + "b".repeat(22)
        val body = """{"items":[{"item":{"uri":"$a"}},{"track":{"uri":"$a"}},
            {"item":null},{"item":{"uri":"spotify:episode:bad"}},
            {"item":{"uri":"$b","is_playable":false}},{"is_local":true,"item":{"uri":"$b"}}]}"""
        assertEquals(listOf(a), SpotifyClient.parseAlarmTracks(body))
        assertNull(SpotifyClient.parseAlarmTracks("invalid"))
        assertEquals(emptyList<String>(), SpotifyClient.parseAlarmTracks("""{"items":[]}"""))
    }

    @Test fun changingTracksPreservesWatchdogGraceButRequiresNewConfirmation() {
        val first = confirmed()
        assertFalse(first.needsFallback(90_000, true))
        val next = first.next("spotify:track:next")
        assertFalse(next.needsFallback(91_000, false))
        assertTrue(next.needsFallback(94_000, false))
    }
}
