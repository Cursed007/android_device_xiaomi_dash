// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.audio

import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import android.util.Log
import java.util.UUID

// Attach only to the selected player's or recorder's positive session ID.
// Exact implementation IDs match dash's audio_effects_config.xml.
internal class SessionEffects {
    private class Handle(
        val session: Int,
        val choice: Int,
        val effect: AudioEffect,
        val restore: () -> Unit,
    )

    private val handles = mutableMapOf<Choice, Handle>()
    private val rejected = mutableMapOf<Choice, Pair<Int, Int>>()

    private fun release(key: Choice) {
        val handle = handles.remove(key) ?: return
        runCatching {
            if (handle.effect.hasControl()) handle.restore()
        }.onFailure { Log.w("DashAudio", "Could not restore $key", it) }
        runCatching { handle.effect.release() }
    }

    // An app can take back its own effect. Do not keep fighting it on every callback.
    private fun update(key: Choice, session: Int, choice: Int): Boolean {
        val old = handles[key]
        val request = session to choice
        if (old != null && old.session == session && old.choice == choice) {
            if (runCatching { old.effect.hasControl() }.getOrDefault(false)) return true
            rejected[key] = request
        }
        release(key)
        if (choice == 0 || session <= 0) {
            rejected.remove(key)
            return true
        }
        if (rejected[key] == request) return false
        var created: AudioEffect? = null
        var restore: (() -> Unit)? = null
        return try {
            val fx = when (key) {
                Choice.SPEAKER -> LoudnessEnhancer(session)
                Choice.MIC -> AudioEffect(AudioEffect.EFFECT_TYPE_NULL, NS, 0, session)
                Choice.GAIN -> AudioEffect(AudioEffect.EFFECT_TYPE_NULL, AGC2, 0, session)
                else -> error("Unexpected effect")
            }
            created = fx
            check(fx.hasControl())
            val wasEnabled = fx.enabled
            val enable = key == Choice.SPEAKER || choice > 1
            when {
                fx is LoudnessEnhancer -> {
                    // This Android effect includes compression. Do not override an existing boost.
                    check(!wasEnabled)
                    val oldGain = fx.targetGain.toInt()
                    restore = { fx.setEnabled(false); fx.setTargetGain(oldGain) }
                    fx.setTargetGain(choice)
                    check(fx.targetGain.toInt() == choice)
                }
                key == Choice.MIC && enable -> {
                    val previous = level(fx)
                    restore = { fx.setParameter(NS_LEVEL, previous); fx.setEnabled(wasEnabled) }
                    check(fx.setParameter(NS_LEVEL, choice - 2) == AudioEffect.SUCCESS)
                    check(level(fx) == choice - 2)
                }
                else -> restore = { fx.setEnabled(wasEnabled) }
            }
            check(fx.setEnabled(enable) == AudioEffect.SUCCESS && fx.enabled == enable)
            handles[key] = Handle(session, choice, fx, checkNotNull(restore))
            rejected.remove(key)
            true
        } catch (e: Exception) {
            runCatching { if (created?.hasControl() == true) restore?.invoke() }
            runCatching { created?.release() }
            rejected[key] = request
            Log.w("DashAudio", "$key unavailable: ${e.javaClass.simpleName}")
            false
        }
    }

    fun apply(plan: SoundPlan): Set<Choice> {
        val failed = mutableSetOf<Choice>()
        if (!update(Choice.MIC, plan.captureSession, plan.suppression)) failed += Choice.MIC
        if (!update(Choice.GAIN, plan.captureSession, plan.gain)) failed += Choice.GAIN
        if (!update(Choice.SPEAKER, plan.playbackSession, plan.gainMb)) failed += Choice.SPEAKER
        return failed
    }

    private fun level(fx: AudioEffect): Int {
        val result = IntArray(1)
        check(fx.getParameter(NS_LEVEL, result) == 1)
        return result[0]
    }

    private companion object {
        const val NS_LEVEL = 0 // effect_ns.h, NS_PARAM_LEVEL
        val NS = UUID.fromString("c06c8400-8e06-11e0-9cb6-0002a5d5c51b")
        val AGC2 = UUID.fromString("89f38e65-d4d2-4d64-ad0e-2b3e799ea886")
    }
}
