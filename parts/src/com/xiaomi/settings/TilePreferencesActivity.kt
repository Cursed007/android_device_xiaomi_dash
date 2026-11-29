/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.xiaomi.settings

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings

/**
 * SystemUI resolves this activity for ACTION_QS_TILE_PREFERENCES when a tile
 * from this package is long-pressed. Without it the fallback is app info.
 * Both QS tiles (HTSR and backlight) are configured in Display settings.
 */
class TilePreferencesActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(Settings.ACTION_DISPLAY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        finish()
    }
}
