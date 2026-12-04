// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.power

import android.app.Application

class PowerProfileApplication : Application() {
    internal lateinit var profiles: PowerProfileController
        private set

    override fun onCreate() {
        super.onCreate()
        profiles = PowerProfileController(this)
        profiles.start()
    }
}
