// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.charging

import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
import android.os.UserHandle
import android.util.Log
import com.xiaomi.settings.touch.GameState
import java.io.File
import java.io.FileOutputStream

/** Only the preference persists. A dead process cannot leave a workload hint asserted. */
internal class SmartCharging(private val context: Context) {
    private val node = File("/sys/devices/virtual/thermal/thermal_message/dash_smart_charge")
    private val prefs = context.getSharedPreferences("dash_charging", Context.MODE_PRIVATE)
    private val worker by lazy {
        Handler(HandlerThread("DashCharging").apply { start() }.looper)
    }
    private var registered = false
    private var requested = false
    private var failed = false
    private var wired = false
    private var level = -1
    private val check = Runnable { update() }
    val enabled get() = prefs.getBoolean("smart", false)
    val available get() = UserHandle.myUserId() == UserHandle.USER_SYSTEM && node.canWrite()

    private val changes = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_BATTERY_CHANGED -> {
                    val plug = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 0)
                    val charge = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    wired = plug == BatteryManager.BATTERY_PLUGGED_AC ||
                        plug == BatteryManager.BATTERY_PLUGGED_USB
                    level = if (scale > 0 && charge in 0..scale) charge * 100 / scale else -1
                }
                Intent.ACTION_POWER_DISCONNECTED -> wired = false
            }
            update()
        }
    }

    fun start() {
        if (enabled && available) worker.post { configure() }
    }

    fun select(value: Boolean): Boolean {
        if (!available) return false
        prefs.edit().putBoolean("smart", value).apply()
        worker.post { configure() }
        return true
    }

    private fun configure() {
        if (enabled && !registered) {
            val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED).apply {
                addAction(Intent.ACTION_POWER_DISCONNECTED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_USER_SWITCHED)
            }
            context.registerReceiver(changes, filter, null, worker, Context.RECEIVER_NOT_EXPORTED)
            registered = true
        } else if (!enabled && registered) {
            context.unregisterReceiver(changes)
            registered = false
            wired = false
        }
        update()
    }

    private fun update() {
        worker.removeCallbacks(check)
        val monitor = enabled && wired && level in 40..90 &&
            context.getSystemService(PowerManager::class.java)?.isInteractive == true
        val active = monitor && runCatching {
            SmartState(
                enabled, wired, true, ActivityManager.getCurrentUser() == UserHandle.USER_SYSTEM,
                context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false,
                context.getSystemService(AudioManager::class.java)?.mode == AudioManager.MODE_NORMAL,
                level,
            ).shouldLimit { GameState.isGameActive(context) }
        }.getOrDefault(false)
        if (active || requested || failed) {
            try {
                FileOutputStream(node).use { it.write(if (active) 49 else 48) }
                requested = active
                failed = false
            } catch (e: Exception) {
                if (!failed) Log.w("DashCharging", "Workload hint unavailable", e)
                failed = true
            }
        }
        // No wake lock. Poll only in the wired, interactive eligibility window.
        if (monitor) worker.postDelayed(check, 5_000L)
    }
}
