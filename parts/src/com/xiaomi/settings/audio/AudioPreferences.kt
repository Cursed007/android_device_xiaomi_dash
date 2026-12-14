// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.audio

import android.widget.Toast
import androidx.preference.ListPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import com.xiaomi.settings.R
import com.xiaomi.settings.power.PowerProfileApplication

internal class AudioPreferences(private val screen: PreferenceFragmentCompat) {
    private val controller = (screen.requireActivity().application as PowerProfileApplication).dashAudio
    private val switches = Effect.values().associateWith { effect ->
        requireNotNull(screen.findPreference<SwitchPreferenceCompat>(effect.key)).apply {
            setOnPreferenceChangeListener { _, enabled ->
                controller.request(effect, effect.overrideFor(enabled as Boolean))
                false
            }
        }
    }
    private val grade = requireNotNull(screen.findPreference<ListPreference>("dash_speaker_grade")).apply {
        entryValues = arrayOf("1", "2")
        summaryProvider = ListPreference.SimpleSummaryProvider.getInstance()
        setOnPreferenceChangeListener { _, level ->
            controller.request(Effect.SPEAKER, (level as String).toInt())
            false
        }
    }
    private val listener: (AudioState) -> Unit = { state ->
        if (state.rejected) {
            Toast.makeText(screen.requireContext(), R.string.dash_audio_failed, Toast.LENGTH_SHORT).show()
        }
        for ((effect, pref) in switches) {
            val requested = state.levels.getValue(effect) > 0
            val eligible = state.route.allows(effect)
            pref.isVisible = requested || when (effect) {
                Effect.DUAL -> android.os.Build.IS_DEBUGGABLE
                Effect.CALL -> state.route.callBoostSupported
                Effect.MIC -> state.route.micSupported
                Effect.LISTEN -> state.route.listenSupported
                Effect.SPEAKER -> state.route.speakerSupported
            }
            pref.isChecked = if (effect == Effect.DUAL) state.route.dualMic == true
                else effect.checked(state.levels.getValue(effect))
            pref.isEnabled = requested || (eligible && state.pending.isEmpty())
            val text = when (effect) {
                Effect.CALL -> listOf(R.string.dash_call_idle, R.string.dash_call_ready, R.string.dash_call_on)
                Effect.DUAL -> listOf(R.string.dash_dual_idle, R.string.dash_dual_ready, R.string.dash_dual_changed)
                Effect.MIC -> listOf(R.string.dash_mic_idle, R.string.dash_mic_ready, R.string.dash_mic_off)
                Effect.LISTEN -> listOf(R.string.dash_listen_idle, R.string.dash_listen_ready, R.string.dash_listen_on)
                Effect.SPEAKER -> listOf(R.string.dash_boost_idle, R.string.dash_boost_ready, R.string.dash_boost_on)
            }
            pref.setSummary(when {
                effect in state.pending -> R.string.dash_reset_failed
                effect == Effect.DUAL && state.route.cellular && state.route.phoneRoute &&
                    state.route.dualMic == null -> R.string.dash_dual_unknown
                requested -> text[2]
                eligible -> text[1]
                else -> text[0]
            })
        }
        val active = state.levels.getValue(Effect.SPEAKER)
        grade.isVisible = active > 0 && state.pending.isEmpty()
        if (active > 0) {
            grade.value = active.toString()
        }
    }
    fun start() = controller.observe(listener)
    fun stop() = controller.remove(listener)
}
