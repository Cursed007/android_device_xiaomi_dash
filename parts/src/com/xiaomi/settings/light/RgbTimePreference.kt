/*
 * SPDX-FileCopyrightText: 2026 DashROM contributors
 * SPDX-License-Identifier: Apache-2.0
 */
package com.xiaomi.settings.light

import android.app.TimePickerDialog
import android.content.Context
import android.content.res.TypedArray
import android.text.format.DateFormat
import android.util.AttributeSet
import androidx.preference.Preference
import java.util.Date
import java.util.TimeZone

/** Stores a local minute-of-day, using the platform picker and user's time format. */
class RgbTimePreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : Preference(context, attrs, defStyleAttr) {
    override fun onGetDefaultValue(a: TypedArray, index: Int): Any = a.getInt(index, 0)

    override fun onSetInitialValue(defaultValue: Any?) = refreshSummary()

    override fun onAttached() {
        super.onAttached()
        refreshSummary()
    }

    private fun currentMinute(): Int {
        // AndroidX passes null for a persisted value. Keep defaults aligned with service policy.
        val fallback = if (key == RgbQuietHours.START_KEY) RgbQuietHours.DEFAULT_START else RgbQuietHours.DEFAULT_END
        return RgbQuietHours.validMinute(getPersistedInt(fallback), fallback)
    }

    fun refreshTimeSummary() = refreshSummary()

    private fun refreshSummary() {
        val minute = currentMinute()
        // Format an abstract local clock time without normalizing it through today's DST gap.
        val format = DateFormat.getTimeFormat(context).apply { timeZone = TimeZone.getTimeZone("UTC") }
        summary = format.format(Date(minute * 60_000L))
    }

    override fun onClick() {
        val minute = currentMinute()
        TimePickerDialog(context, { _, hour, selectedMinute ->
            val value = hour * 60 + selectedMinute
            if (value in 0..1439 && callChangeListener(value) && persistInt(value)) {
                refreshSummary()
                notifyChanged()
            }
        }, minute / 60, minute % 60, DateFormat.is24HourFormat(context)).show()
    }
}
