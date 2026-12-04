/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.xiaomi.settings

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import com.xiaomi.settings.light.BacklightTileService
import com.xiaomi.settings.light.LightSettingsActivity

class TilePreferencesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val tile = intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName::class.java)
        val destination = if (tile == ComponentName(this, BacklightTileService::class.java)) {
            LightSettingsActivity::class.java
        } else {
            DashPartsActivity::class.java
        }
        startActivity(Intent(this, destination))
        finish()
    }
}
