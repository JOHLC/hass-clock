package io.github.leerumax.hassclock.util

import android.content.Context
import android.text.format.DateFormat
import io.github.leerumax.hassclock.data.ClockStore
import io.github.leerumax.hassclock.model.Alarm
import io.github.leerumax.hassclock.model.ClockFormat
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Presentation only. Scheduled hours and HA payloads stay on the 0..23 clock. */
class ClockDisplay(val is24Hour: Boolean, val locale: Locale) {
    private val minutes = DateTimeFormatter.ofPattern(pattern(), locale)
    private val seconds = DateTimeFormatter.ofPattern(pattern(showSeconds = true), locale)
    private val marker = DateTimeFormatter.ofPattern("a", locale)

    fun pattern(showSeconds: Boolean = false): String = when {
        is24Hour -> if (showSeconds) "HH:mm:ss" else "HH:mm"
        else -> if (showSeconds) "h:mm:ss a" else "h:mm a"
    }

    fun format(time: LocalTime, showSeconds: Boolean = false): String =
        time.format(if (showSeconds) seconds else minutes)

    fun format(hour: Int, minute: Int): String = format(LocalTime.of(hour, minute))
    fun format(alarm: Alarm): String = format(alarm.hour, alarm.minute)

    fun hourText(hour: Int): String =
        if (is24Hour) "%02d".format(locale, hour) else "%d".format(locale, (hour + 11) % 12 + 1)

    fun period(pm: Boolean): String = (if (pm) LocalTime.NOON else LocalTime.MIDNIGHT).format(marker)

    fun dialLabel(hour: Int): String = if (is24Hour) hour.toString() else
        "${hourText(hour)} ${period(hour >= 12)}"

    companion object {
        fun withPeriod(hour: Int, pm: Boolean): Int = hour % 12 + if (pm) 12 else 0
    }
}

fun Context.clockDisplay(
    preference: ClockFormat = ClockStore.get(this).current.settings.clockFormat,
): ClockDisplay = ClockDisplay(
    preference.use24Hour(DateFormat.is24HourFormat(this)),
    LocaleHelper.activeLocale(this),
)
