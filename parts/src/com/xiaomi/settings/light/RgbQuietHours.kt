/*
 * SPDX-FileCopyrightText: 2026 DashROM contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package com.xiaomi.settings.light

import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZonedDateTime

/** Local-time policy and one lifecycle-owned boundary; no hardware or Android dependency. */
class RgbQuietHours(
    private val now: () -> ZonedDateTime,
    private val schedule: (Long, () -> Unit) -> Boolean,
    private val cancelAlarm: () -> Unit,
    private val onChanged: () -> Unit,
) {
    private data class Config(
        val master: Boolean = false,
        val enabled: Boolean = false,
        val start: Int = DEFAULT_START,
        val end: Int = DEFAULT_END,
    )

    @Volatile private var config = Config()
    @Volatile private var stopped = false
    @Volatile private var alarmAvailable = true
    private var generation = 0L

    fun isSuppressed(): Boolean {
        val current = config
        if (stopped || !current.master) return true
        if (!current.enabled || current.start == current.end) return false
        // If no boundary can be armed, pause decorative output until another policy event.
        if (!alarmAvailable) return true
        val time = now().toLocalTime()
        val minute = time.hour * 60 + time.minute
        return if (current.start < current.end) {
            minute >= current.start && minute < current.end
        } else {
            minute >= current.start || minute < current.end
        }
    }

    /** Called on the service's LED handler for preference, clock and timezone changes. */
    @Synchronized
    fun update(master: Boolean, enabled: Boolean, start: Int, end: Int) {
        config = Config(master, enabled, validMinute(start, DEFAULT_START), validMinute(end, DEFAULT_END))
        refresh()
    }

    @Synchronized
    fun refresh() {
        cancelAlarm()
        val token = ++generation
        if (stopped) return
        val current = config
        alarmAvailable = true
        if (current.master && current.enabled && current.start != current.end) {
            alarmAvailable = schedule(nextBoundary(now(), current.start, current.end)) {
                if (!stopped && token == generation) refresh()
            }
        }
        onChanged()
    }

    @Synchronized
    fun stop() {
        stopped = true
        ++generation
        cancelAlarm()
    }

    private fun nextBoundary(at: ZonedDateTime, start: Int, end: Int): Long {
        val instant = at.toInstant()
        val zone = at.zone
        val candidates = mutableListOf<java.time.Instant>()
        for (day in 0L..1L) {
            for (minute in intArrayOf(start, end)) {
                val local = LocalDateTime.of(at.toLocalDate().plusDays(day), LocalTime.of(minute / 60, minute % 60))
                val offsets = zone.rules.getValidOffsets(local)
                if (offsets.isEmpty()) {
                    // A boundary in a spring gap becomes effective when the clock jumps.
                    candidates.add(zone.rules.getTransition(local).instant)
                } else {
                    // Both occurrences matter when a local time repeats in autumn.
                    offsets.forEach { candidates.add(local.toInstant(it)) }
                }
            }
        }
        // A backwards clock jump can cross the predicate without crossing a configured time.
        zone.rules.nextTransition(instant)?.let { candidates.add(it.instant) }
        return candidates.filter { it > instant }.minOrNull()!!.toEpochMilli()
    }

    companion object {
        const val ENABLED_KEY = "light_quiet_hours_enable"
        const val START_KEY = "light_quiet_hours_start"
        const val END_KEY = "light_quiet_hours_end"
        const val DEFAULT_START = 22 * 60
        const val DEFAULT_END = 7 * 60

        fun validMinute(value: Int, fallback: Int): Int = value.takeIf { it in 0..1439 } ?: fallback
    }
}
