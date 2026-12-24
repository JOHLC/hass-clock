package io.github.leerumax.hassclock.alarm

/** Main-thread only. Relinquish control if the user or output device changes the level. */
internal class RingVolume(private val read: () -> Int, private val write: (Int) -> Unit) {
    private var original: Int? = null
    private var applied: Int? = null

    fun set(level: Int) {
        val current = read()
        if (original == null) original = current
        else if (current != applied) {
            applied = null
            return
        }
        if (current != level) {
            write(level)
            // Android can clamp an app's alarm volume above the requested fade level.
            applied = read()
        } else {
            applied = current
        }
    }

    fun restore() {
        val saved = original ?: return
        val expected = applied
        original = null
        applied = null
        if (expected != null && expected != saved && read() == expected) write(saved)
    }
}

/** Never let a stalled Web API request delay the local alarm. */
internal class PhonePlaybackWatchdog(private val needsConnect: Boolean) {
    private var confirmed = false
    private var heardPlayback = false
    private var silentSince: Long? = null

    fun confirm() { confirmed = true }

    fun needsRingtone(elapsedMs: Long, localMusic: Boolean): Boolean {
        if (elapsedMs < 12_000L) return false
        if (needsConnect && !confirmed) return true
        if (localMusic) {
            heardPlayback = true
            silentSince = null
            return false
        }
        // Allow a short gap between tracks after successful startup.
        if (silentSince == null) silentSince = elapsedMs
        return !heardPlayback || elapsedMs - checkNotNull(silentSince) >= 4_000L
    }
}
