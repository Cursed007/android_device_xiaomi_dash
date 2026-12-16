// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.power

import android.app.Application
import com.xiaomi.settings.charging.SmartCharging
import com.xiaomi.settings.audio.DashAudio

class PowerProfileApplication : Application() {
    internal lateinit var charging: SmartCharging
        private set
    internal lateinit var dashAudio: DashAudio
        private set
    internal lateinit var profiles: PowerProfileController
        private set

    override fun onCreate() {
        super.onCreate()
        profiles = PowerProfileController(this)
        profiles.start()
        dashAudio = DashAudio(this)
        charging = SmartCharging(this).also { it.start() }
    }
}
