// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.power

import android.content.Context
import android.database.ContentObserver
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.os.ServiceManager
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import google.hardware.power.extension.pixel.IPowerExt

internal class PowerProfileController(
    context: Context,
    private val readKernel: () -> KernelPowerState = { KernelPowerState.read() },
    private val elapsedMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private val resolver = context.contentResolver
    val isOwner = context.getSystemService(UserManager::class.java)?.isSystemUser == true
    private val worker = Handler(HandlerThread("DashPowerProfiles").apply { start() }.looper)
    private val main = Handler(Looper.getMainLooper())
    private val reconcile = Runnable { reconcileProfile() }
    private var retryDelayMs = 1_000L
    private var observing = false
    private var ext: IPowerExt? = null
    private var death: IBinder.DeathRecipient? = null
    private var submitted: PowerProfile? = null
    private var serviceUnavailable = false
    private var requestedAt = 0L
    private var lastSampledProfile: PowerProfile? = null
    private var firstMatchAt: Long? = null
    private val observer = object : ContentObserver(worker) {
        override fun onChange(selfChange: Boolean) = reconcileProfile()
    }

    enum class Status { WAITING, CHECKING, MATCHED, DIFFERENT, UNREADABLE, UNAVAILABLE }
    data class Snapshot(val selected: PowerProfile?, val status: Status)

    fun start() {
        if (isOwner) worker.post(reconcile)
    }

    private fun readSelection() = PowerProfile.fromKey(Settings.Global.getString(resolver, KEY))

    fun select(profile: PowerProfile, onSaved: (Boolean) -> Unit) {
        worker.post {
            val resubmit = submitted == profile
            val saved = isOwner && runCatching {
                Settings.Global.putString(resolver, KEY, profile.key)
            }.getOrDefault(false)
            if (saved) {
                if (resubmit) submitted = null
                reconcileProfile()
            }
            main.post { onSaved(saved) }
        }
    }

    private fun connect(): IPowerExt? {
        ext?.let { return it }
        val binder = ServiceManager.checkService("android.hardware.power.IPower/default")
            ?.extension ?: return null
        val service = IPowerExt.Stub.asInterface(binder) ?: return null
        val recipient = IBinder.DeathRecipient {
            worker.post {
                if (ext?.asBinder() == binder) {
                    disconnect()
                    reconcileProfile()
                }
            }
        }
        binder.linkToDeath(recipient, 0)
        ext = service
        death = recipient
        return service
    }

    private fun disconnect() {
        death?.let { recipient -> runCatching { ext?.asBinder()?.unlinkToDeath(recipient, 0) } }
        ext = null
        death = null
        submitted = null
    }

    private fun reconcileProfile() {
        worker.removeCallbacks(reconcile)
        try {
            if (!observing) {
                resolver.registerContentObserver(Settings.Global.getUriFor(KEY), false, observer)
                observing = true
            }
            val profile = readSelection()
            val service = connect()
            if (service != null) {
                if (submitted == profile) return
                if (PowerProfile.entries.mapNotNull { it.hint }.all { service.isModeSupported(it) }) {
                    profile.submit { hint, enabled -> service.setMode(hint, enabled) }
                    submitted = profile
                    retryDelayMs = 1_000L
                    serviceUnavailable = false
                    requestedAt = elapsedMs()
                    firstMatchAt = null
                    return
                }
            }
        } catch (e: Exception) {
            Log.w("DashPowerProfiles", "Power profile submission failed", e)
            disconnect()
        }
        submitted = null
        serviceUnavailable = true
        firstMatchAt = null
        worker.postDelayed(reconcile, retryDelayMs)
        retryDelayMs = (retryDelayMs * 2).coerceAtMost(60_000L)
    }

    fun snapshot(callback: (Snapshot) -> Unit) {
        worker.post {
            val before = runCatching { readSelection() }.getOrNull()
            val kernel = readKernel()
            val selected = runCatching { readSelection() }.getOrNull()
            val now = elapsedMs()
            if (selected != lastSampledProfile || before != selected) firstMatchAt = null
            lastSampledProfile = selected
            val status = when {
                selected == null -> Status.UNREADABLE
                before != selected -> Status.WAITING
                isOwner && serviceUnavailable -> Status.UNAVAILABLE
                isOwner && selected != submitted -> Status.WAITING
                else -> verify(selected, kernel, now)
            }
            val snapshot = Snapshot(selected, status)
            main.post { callback(snapshot) }
        }
    }

    private fun verify(profile: PowerProfile, kernel: KernelPowerState, now: Long): Status {
        when (kernel.matches(profile)) {
            true -> {
                val first = firstMatchAt ?: now.also { firstMatchAt = it }
                return if (now - first >= CONFIRM_MS) Status.MATCHED else Status.CHECKING
            }
            false -> {
                firstMatchAt = null
                return if (isOwner && now - requestedAt < SETTLE_MS) Status.CHECKING else Status.DIFFERENT
            }
            null -> {
                firstMatchAt = null
                return Status.UNREADABLE
            }
        }
    }

    companion object {
        private const val CONFIRM_MS = 250L
        private const val SETTLE_MS = 3_000L
        private const val KEY = "dash_global_power_profile"
    }
}
