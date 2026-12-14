/* SPDX-License-Identifier: Apache-2.0 */
package com.xiaomi.settings

import android.database.ContentObserver
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.preference.ListPreference
import com.xiaomi.settings.audio.AudioPreferences
import com.xiaomi.settings.charging.DashChargingSpeed
import androidx.preference.SwitchPreferenceCompat
import com.android.settingslib.collapsingtoolbar.CollapsingToolbarBaseActivity
import com.android.settingslib.widget.SettingsBasePreferenceFragment
import com.xiaomi.settings.touch.TouchReportRateService

class DashPartsActivity : CollapsingToolbarBaseActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
                .replace(com.android.settingslib.collapsingtoolbar.R.id.content_frame, DashPartsFragment())
                .commit()
        }
    }
}

class DashPartsFragment : SettingsBasePreferenceFragment() {
    private lateinit var audio: AudioPreferences
    private lateinit var chargingSpeed: DashChargingSpeed
    private lateinit var touch: SwitchPreferenceCompat
    private val touchObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            if (isAdded) refreshTouch()
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.dash_parts, rootKey)
        audio = AudioPreferences(this)
        chargingSpeed = DashChargingSpeed(requireNotNull(findPreference<ListPreference>("charging_speed")))
        touch = requireNotNull(findPreference<SwitchPreferenceCompat>("htsr"))
        touch.setOnPreferenceChangeListener { _, checked ->
            TouchReportRateService.setForced(requireContext(), checked as Boolean)
        }
    }

    override fun onResume() {
        super.onResume()
        touch.isVisible = TouchReportRateService.isReportRateWritable()
        requireContext().contentResolver.registerContentObserver(
            Settings.System.getUriFor(TouchReportRateService.SETTING_KEY), false, touchObserver,
        )
        refreshTouch()
        chargingSpeed.refresh()
        audio.start()
    }

    override fun onPause() {
        requireContext().contentResolver.unregisterContentObserver(touchObserver)
        audio.stop()
        super.onPause()
    }

    private fun refreshTouch() {
        touch.isChecked = TouchReportRateService.isForced(requireContext())
    }
}
