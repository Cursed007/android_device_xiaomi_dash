// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.audio

import android.widget.Toast
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.xiaomi.settings.R
import com.xiaomi.settings.power.PowerProfileApplication

internal class AudioPreferences(private val screen: PreferenceFragmentCompat) {
    private val controller = (screen.requireActivity().application as? PowerProfileApplication)?.dashAudio
    private val controls = SoundControl.values().associateWith { control ->
        requireNotNull(screen.findPreference<Preference>(control.key)).apply {
            isEnabled = false
            if (this is ListPreference) {
                entryValues = Array<CharSequence>(control.max + 1) { it.toString() }
                isPersistent = false
            }
            setOnPreferenceChangeListener { _, new ->
                val value = when (new) {
                    is Boolean -> if (new) 1 else 0
                    is String -> new.toIntOrNull()
                    else -> null
                }
                if (value != null && value in 0..control.max) controller?.save(control, value)
                false // reflect the saved value only after the worker has committed it
            }
        }
    }

    init {
        screen.findPreference<Preference>("dash_audio")?.isVisible = controller != null
    }

    private val listener: (AudioState) -> Unit = { state ->
        if (state.saveError) {
            Toast.makeText(screen.requireContext(), R.string.dash_audio_save_error, Toast.LENGTH_SHORT).show()
        }
        for ((control, pref) in controls) {
            val value = control.selected(state.values)
            val status = screen.getString(state.status.getValue(control.choice))
            pref.isEnabled = state.owner
            when (pref) {
                is ListPreference -> {
                    pref.value = value.toString()
                    // ListPreference formats raw summaries. A provider keeps 200% and 400% literal.
                    pref.setSummaryProvider(Preference.SummaryProvider<ListPreference> { item ->
                        item.context.getString(R.string.dash_audio_summary, item.entry, status)
                    })
                }
                is SwitchPreferenceCompat -> {
                    pref.isChecked = value == 1
                    pref.summary = status
                }
            }
        }
    }

    fun start() {
        controller?.observe(listener)
    }
    fun stop() = controller?.remove(listener)
}
