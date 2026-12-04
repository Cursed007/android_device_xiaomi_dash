// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.charging

import android.os.RemoteException
import android.os.ServiceManager
import android.util.Log
import android.widget.Toast
import androidx.preference.ListPreference
import com.xiaomi.settings.R
import lineageos.app.LineageContextConstants
import lineageos.health.IHealthInterface
import vendor.lineage.health.FastChargeMode

/** The framework owns the selected policy. Show its readback after every change. */
internal class DashChargingSpeed(private val row: ListPreference) {
    private val labels = mapOf(
        FastChargeMode.FAST_CHARGE to R.string.dash_speed_balanced,
        FastChargeMode.SUPER_FAST_CHARGE to R.string.dash_speed_top,
    )

    init {
        row.setOnPreferenceChangeListener { _, value ->
            val mode = value.toString().toIntOrNull()
            val applied = mode != null && mode in labels && withService { it.setFastChargeMode(mode) } == true
            refresh()
            if (!applied || row.value != value.toString()) {
                Toast.makeText(row.context, R.string.dash_speed_failed, Toast.LENGTH_SHORT).show()
            }
            false
        }
    }

    fun refresh() {
        val state = withService { health ->
            val supported = health.supportedFastChargeModes ?: intArrayOf()
            val modes = labels.keys.filter { it in supported }
            modes to if (modes.isEmpty()) null else health.fastChargeMode
        }
        val modes = state?.first.orEmpty()
        row.entries = modes.map { row.context.getString(labels.getValue(it)) }.toTypedArray()
        row.entryValues = modes.map { it.toString() }.toTypedArray()
        row.value = state?.second?.takeIf { it in modes }?.toString()
        row.isEnabled = modes.isNotEmpty()
        row.summary = row.entry ?: row.context.getString(R.string.dash_charging_unavailable)
    }

    private fun <T> withService(action: (IHealthInterface) -> T): T? = try {
        IHealthInterface.Stub.asInterface(
            ServiceManager.checkService(LineageContextConstants.LINEAGE_HEALTH_INTERFACE)
        )?.let(action)
    } catch (e: RemoteException) {
        Log.w("DashChargingSpeed", "Charging service unavailable", e)
        null
    } catch (e: RuntimeException) {
        Log.w("DashChargingSpeed", "Charging operation failed", e)
        null
    }
}
