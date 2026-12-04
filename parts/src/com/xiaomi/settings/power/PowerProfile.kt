// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.power

internal enum class PowerProfile(val key: String, val hint: String?) {
    ECO("eco", "DASH_ECO"),
    BALANCED("balanced", null),
    PERFORMANCE("performance", "DASH_PERFORMANCE");

    // Reconcile from an unknown HAL state, including a Parts process restart.
    // End only our own hints. Other framework requests retain their lifetimes.
    fun submit(setMode: (String, Boolean) -> Unit) {
        for (other in entries) {
            if (other != this) other.hint?.let { setMode(it, false) }
        }
        hint?.let { setMode(it, true) }
    }

    companion object {
        fun fromKey(value: String?) = entries.firstOrNull { it.key == value } ?: BALANCED
    }
}
