// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.audio

import android.os.Build
import android.widget.Toast
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.xiaomi.settings.R
import com.xiaomi.settings.power.PowerProfileApplication

internal class AudioPreferences(private val screen: PreferenceFragmentCompat) {
    private val controller = (screen.requireActivity().application as? PowerProfileApplication)?.dashAudio
    private val controls = Choice.values().associateWith { choice ->
        requireNotNull(screen.findPreference<Preference>(choice.key)).apply {
            isEnabled = false
            if (this is ListPreference) {
                entryValues = Array<CharSequence>(choice.max + 1) { it.toString() }
                isPersistent = false
                // ListPreference treats a summary as a format string. Show percentages literally.
                if (choice == Choice.GRADE) {
                    setSummaryProvider(ListPreference.SimpleSummaryProvider.getInstance())
                }
            }
            setOnPreferenceChangeListener { _, new ->
                val value = when (new) {
                    is Boolean -> if (new) 1 else 0
                    is String -> new.toIntOrNull()
                    else -> null
                }
                if (value != null && value in 0..choice.max) controller?.save(choice, value)
                false // reflect the saved value only after the worker has committed it
            }
        }
    }

    init {
        screen.findPreference<Preference>("dash_audio")?.isVisible = Build.IS_DEBUGGABLE && controller != null
    }

    private val listener: (AudioState) -> Unit = { state ->
        if (state.saveError) {
            Toast.makeText(screen.requireContext(), R.string.dash_audio_save_error, Toast.LENGTH_SHORT).show()
        }
        for ((key, pref) in controls) {
            val value = state.values.getValue(key)
            val status = screen.getString(state.status.getValue(key))
            pref.isEnabled = state.owner
            when (pref) {
                is ListPreference -> {
                    pref.value = value.toString()
                    if (key != Choice.GRADE) {
                        pref.summary = screen.getString(R.string.dash_audio_summary, pref.entry, status)
                    }
                }
                is SwitchPreferenceCompat -> {
                    pref.isChecked = value == 1
                    pref.summary = status
                }
            }
        }
    }

    fun start() {
        if (Build.IS_DEBUGGABLE) controller?.observe(listener)
    }
    fun stop() = controller?.remove(listener)
}
