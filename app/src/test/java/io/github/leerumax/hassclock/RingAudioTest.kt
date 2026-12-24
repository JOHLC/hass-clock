package io.github.leerumax.hassclock

import io.github.leerumax.hassclock.alarm.PhonePlaybackWatchdog
import io.github.leerumax.hassclock.alarm.RingVolume
import io.github.leerumax.hassclock.model.SpotifyDevice
import io.github.leerumax.hassclock.spotify.SpotifyClient
import org.junit.Assert.*
import org.junit.Test

class RingAudioTest {
    @Test fun clampedAlarmRestoresAfterQuietFade() {
        var level = 7
        val volume = RingVolume({ level }, { level = it.coerceAtLeast(3) })
        volume.set(1)
        volume.set(2)
        volume.set(3)
        assertEquals(3, level)
        volume.restore()
        assertEquals(7, level)
    }

    @Test fun clampedStartAllowsFadeAndRespectsLaterUserAdjustment() {
        var level = 7
        val volume = RingVolume({ level }, { level = it.coerceAtLeast(3) })
        volume.set(1)
        volume.set(4)
        assertEquals(4, level)
        level = 5
        volume.set(6)
        volume.restore()
        assertEquals(5, level)
    }

    @Test fun restoresOriginalAcrossFadeAndRepeatedCleanup() {
        var level = 4
        val volume = RingVolume({ level }, { level = it })
        volume.set(6)
        volume.set(25)
        assertEquals(25, level)
        volume.restore()
        assertEquals(4, level)
        level = 12
        volume.restore()
        assertEquals(12, level)
    }

    @Test fun manualChangesOverrideFadeAndRestore() {
        var level = 4
        val volume = RingVolume({ level }, { level = it })
        volume.set(18)
        level = 8
        volume.set(25)
        assertEquals(8, level)
        volume.restore()
        assertEquals(8, level)
        volume.set(22)
        volume.restore()
        assertEquals(8, level)
    }

    @Test fun fadeStopsOnceAManualOverrideWasSeen() {
        var level = 4
        val volume = RingVolume({ level }, { level = it })
        volume.set(12)
        level = 8
        volume.set(16)
        level = 12
        volume.set(20)
        volume.restore()
        assertEquals(12, level)
    }

    @Test fun fallbackKeepsMediaAndAlarmLevelsSeparate() {
        var music = 0
        var alarm = 7
        val mediaVolume = RingVolume({ music }, { music = it })
        val alarmVolume = RingVolume({ alarm }, { alarm = it })
        mediaVolume.set(25)
        mediaVolume.restore()
        alarmVolume.set(5)
        assertEquals(0, music)
        assertEquals(5, alarm)
        alarmVolume.restore()
        assertEquals(7, alarm)
    }

    @Test fun unrelatedMusicDoesNotSuppressFallbackWhenConnectStalls() {
        val watch = PhonePlaybackWatchdog(true)
        assertFalse(watch.needsRingtone(11_999, true))
        assertTrue(watch.needsRingtone(12_000, true))
    }

    @Test fun remoteSuccessWithoutLocalMusicStillFallsBack() {
        val watch = PhonePlaybackWatchdog(true)
        watch.confirm()
        assertTrue(watch.needsRingtone(12_125, false))
    }

    @Test fun toleratesTrackGapButDetectsInterruptedPlayback() {
        val watch = PhonePlaybackWatchdog(true)
        watch.confirm()
        assertFalse(watch.needsRingtone(12_000, true))
        assertFalse(watch.needsRingtone(14_000, false))
        assertFalse(watch.needsRingtone(16_000, true))
        assertFalse(watch.needsRingtone(30_000, false))
        assertTrue(watch.needsRingtone(34_000, false))
    }

    @Test fun intentOnlyPlaybackDoesNotRequireWebApi() {
        assertFalse(PhonePlaybackWatchdog(false).needsRingtone(12_000, true))
        assertTrue(PhonePlaybackWatchdog(false).needsRingtone(12_000, false))
    }

    @Test fun onlyExpectedDeviceAndContentCountAsConfirmation() {
        val body = """{"device":{"id":"phone","volume_percent":60},"is_playing":true,
            "context":{"uri":"spotify:playlist:test"},"item":{"uri":"spotify:track:song"}}"""
        fun matches(json: String) = SpotifyClient.matchesPhonePlayback(json, "phone", "spotify:playlist:test")
        assertTrue(matches(body))
        assertTrue(SpotifyClient.matchesPhonePlayback(body, "phone", "spotify:track:song"))
        assertFalse(matches(body.replace("60", "0")))
        assertFalse(matches(body.replace("true", "false")))
        assertFalse(matches(body.replace("phone", "TV")))
        assertFalse(matches(body.replace("test", "other")))
        assertFalse(matches("invalid"))
    }

    @Test fun ambiguousPhonesDoNotDefaultToActiveRemoteDevice() {
        val other = SpotifyDevice("a", "Other", "Smartphone", isActive = true)
        val phone = SpotifyDevice("b", "Pixel", "Smartphone")
        val devices = listOf(other, phone)
        assertEquals(phone, SpotifyClient.phoneForAlarm(devices, "Pixel"))
        assertNull(SpotifyClient.phoneForAlarm(devices, "Unknown"))
        assertNull(SpotifyClient.phoneForAlarm(listOf(SpotifyDevice("c", "Pixel", "TV")), "Pixel"))
    }
}
