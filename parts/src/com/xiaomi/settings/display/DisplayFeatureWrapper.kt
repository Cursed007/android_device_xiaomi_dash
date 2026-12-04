/*
 * SPDX-FileCopyrightText: Paranoid Android
 * SPDX-License-Identifier: Apache-2.0
 */

package com.xiaomi.settings.display

import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.ServiceManager
import android.util.Log
import vendor.xiaomi.hardware.displayfeature_aidl.IDisplayFeature

object DisplayFeatureWrapper {

    private const val TAG = "DisplayFeatureWrapper"
    private const val RETRY_DELAY_MS = 200L
    private const val RETRY_MAX_DELAY_MS = 1600L
    private const val RETRY_MAX_ATTEMPTS = 5

    private val handler = Handler(HandlerThread(TAG).apply { start() }.looper)
    private val lock = Any()
    private var desiredFeatures = emptyList<Triple<Int, Int, Int>>()
    private var generation = 0L

    // Binder state belongs to the worker. No lookup or transaction runs on the caller.
    private var displayFeature: IDisplayFeature? = null
    private var deathRecipient: IBinder.DeathRecipient? = null
    private var retryGeneration = -1L
    private var retryAttempt = 0
    private val retry = Runnable { applyDesiredState() }

    fun setFeatures(features: List<Triple<Int, Int, Int>>) {
        synchronized(lock) {
            desiredFeatures = features.toList()
            generation++
            handler.removeCallbacks(retry)
            handler.post(retry)
        }
    }

    fun clear() = setFeatures(emptyList())

    private fun isCurrent(expectedGeneration: Long): Boolean =
        synchronized(lock) { generation == expectedGeneration }

    private fun invalidate() {
        val service = displayFeature
        val recipient = deathRecipient
        displayFeature = null
        deathRecipient = null
        if (service != null && recipient != null) {
            runCatching { service.asBinder().unlinkToDeath(recipient, 0) }
        }
    }

    private fun getDisplayFeature(): IDisplayFeature? {
        displayFeature?.let { return it }
        return runCatching {
                val binder = ServiceManager.checkService("${IDisplayFeature.DESCRIPTOR}/default")
                    ?: return null
                val service = IDisplayFeature.Stub.asInterface(Binder.allowBlocking(binder))
                val recipient = IBinder.DeathRecipient {
                    handler.post {
                        // A late death from an old connection must not clear its replacement.
                        if (displayFeature?.asBinder() === binder) {
                            invalidate()
                            retryAttempt = 0
                            handler.removeCallbacks(retry)
                            handler.post(retry)
                        }
                    }
                }
                binder.linkToDeath(recipient, 0)
                displayFeature = service
                deathRecipient = recipient
                service
            }
            .onFailure { e -> Log.e(TAG, "getDisplayFeature failed", e) }
            .getOrNull()
    }

    private fun applyDesiredState() {
        val (expectedGeneration, features) = synchronized(lock) { generation to desiredFeatures }
        if (features.isEmpty()) {
            invalidate()
            return
        }
        if (retryGeneration != expectedGeneration) {
            retryGeneration = expectedGeneration
            retryAttempt = 0
        }
        val service = getDisplayFeature()
        if (service != null) {
            try {
                for ((mode, value, cookie) in features) {
                    if (!isCurrent(expectedGeneration)) return
                    service.setFeature(/*displayId*/ 0, mode, value, cookie)
                }
                return
            } catch (e: Exception) {
                Log.e(TAG, "setFeatures failed", e)
                invalidate()
            }
        }
        synchronized(lock) {
            if (generation != expectedGeneration) return
            if (retryAttempt >= RETRY_MAX_ATTEMPTS) {
                Log.e(TAG, "Display service unavailable; awaiting a new request")
                return
            }
            val delay = (RETRY_DELAY_MS shl retryAttempt).coerceAtMost(RETRY_MAX_DELAY_MS)
            retryAttempt++
            handler.removeCallbacks(retry)
            handler.postDelayed(retry, delay)
        }
    }
}
