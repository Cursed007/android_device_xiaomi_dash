// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.power

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.android.settingslib.widget.SelectorWithWidgetPreference
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.xiaomi.settings.R

class PowerProfileActivity : CollapsingToolbarBaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(com.android.settingslib.collapsingtoolbar.R.id.content_frame, PowerProfileFragment())
                .commit()
        }
    }
}

class PowerProfileFragment : SettingsBasePreferenceFragment() {
    private data class Choice(val row: SelectorWithWidgetPreference, val description: CharSequence)

    private lateinit var choices: Map<PowerProfile, Choice>
    private lateinit var profiles: PowerProfileController
    private val main = Handler(Looper.getMainLooper())
    private val refresh = Runnable { refreshSnapshot() }
    private var generation = 0

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.dash_power_profiles, rootKey)
        // A persistent process may still own the previous APK during a staged update.
        val owner = requireActivity().application as? PowerProfileApplication
        if (owner == null) {
            preferenceScreen.isEnabled = false
            return
        }
        profiles = owner.profiles
        choices = PowerProfile.entries.associateWith { profile ->
            val row = requireNotNull(findPreference<SelectorWithWidgetPreference>(profile.key)).apply {
                isEnabled = profiles.isOwner
                setOnClickListener { select(profile) }
            }
            Choice(row, requireNotNull(row.summary))
        }
    }

    private fun select(profile: PowerProfile) {
        val request = ++generation
        main.removeCallbacks(refresh)
        showSelection(profile, getString(R.string.dash_power_checking))
        profiles.select(profile) onSaved@{ saved ->
            if (!isResumed || request != generation) return@onSaved
            if (!saved) Toast.makeText(requireContext(), R.string.dash_power_save_failed, Toast.LENGTH_SHORT).show()
            refreshSnapshot()
        }
    }

    override fun onResume() {
        super.onResume()
        if (::profiles.isInitialized) refreshSnapshot()
    }

    override fun onPause() {
        generation++
        main.removeCallbacks(refresh)
        super.onPause()
    }

    private fun refreshSnapshot() {
        val request = ++generation
        main.removeCallbacks(refresh)
        profiles.snapshot { state ->
            if (!isResumed || request != generation) return@snapshot
            val text = when (state.status) {
                PowerProfileController.Status.WAITING -> R.string.dash_power_waiting
                PowerProfileController.Status.UNAVAILABLE -> R.string.dash_power_unavailable
                PowerProfileController.Status.CHECKING -> R.string.dash_power_checking
                PowerProfileController.Status.MATCHED -> R.string.dash_power_matched
                PowerProfileController.Status.DIFFERENT -> R.string.dash_power_different
                PowerProfileController.Status.UNREADABLE -> R.string.dash_power_unreadable
            }
            val message = getString(if (state.selected == null) R.string.dash_power_selection_unknown else text)
            showSelection(state.selected, if (profiles.isOwner) message else getString(R.string.dash_power_owner_only, message))
            main.postDelayed(refresh, if (state.status == PowerProfileController.Status.CHECKING) 500L else 2_000L)
        }
    }

    private fun showSelection(selected: PowerProfile?, message: String) {
        for ((profile, choice) in choices) {
            choice.row.isChecked = selected == profile
            choice.row.summary = if (profile == (selected ?: PowerProfile.BALANCED)) {
                getString(R.string.dash_power_option_status, choice.description, message)
            } else {
                choice.description
            }
        }
    }
}
