// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.audio

internal enum class Effect(val key: String, private val defaultOn: Boolean = false) {
    // The matching MediaTek stream manager initializes its Fluence TX flag to true.
    MIC("dash_mic_cleanup", defaultOn = true),
    LISTEN("dash_listen_cleanup"),
    CALL("dash_call_boost"),
    DUAL("dash_dual_mic"),
    SPEAKER("dash_speaker_boost");

    // Level zero means use the vendor default. Nonzero means a temporary override.
    fun checked(level: Int) = defaultOn != (level != 0)
    fun overrideFor(checked: Boolean) = if (checked == defaultOn) 0 else 1
}

// If Android gives no per-player route, only accept an unambiguous local output.
internal fun speakerPlayback(
    speaker: Int,
    policyOutputs: List<Int>,
    playerOutputs: List<List<Int>>,
    externalOutputConnected: Boolean,
): Boolean {
    if (policyOutputs.singleOrNull() != speaker || playerOutputs.isEmpty()) return false
    return playerOutputs.all { outputs ->
        outputs.singleOrNull() == speaker || (outputs.isEmpty() && !externalOutputConnected)
    }
}

internal data class AudioRoute(
    val cellularMode: Boolean = false,
    val micSession: Int = 0,
    val mediaSession: Int = 0,
    val cellular: Boolean = false,
    val phoneRoute: Boolean = false,
    val callAtMax: Boolean = false,
    val dualMic: Boolean? = null,
    val callBoostSupported: Boolean = false,
    val internetCall: Boolean = false,
    val phoneMic: Boolean = false,
    val callDevice: Int = 0,
    val speakerCall: Boolean = false,
    val earpieceCall: Boolean = false,
    val wiredCall: Boolean = false,
    val mediaOnly: Boolean = false,
    val mediaVolume: Int = 0,
    val mediaMax: Int = 0,
    val micSupported: Boolean = false,
    val listenSupported: Boolean = false,
    val speakerSupported: Boolean = false,
) {
    fun allows(effect: Effect) = when (effect) {
        Effect.DUAL -> cellular && !internetCall && phoneRoute && callDevice != 0 && dualMic != null
        Effect.CALL -> cellular && !internetCall && phoneRoute && callDevice != 0 &&
            callBoostSupported && callAtMax
        Effect.MIC -> micSupported && internetCall && phoneMic && callDevice != 0
        Effect.LISTEN -> listenSupported && internetCall && (speakerCall || wiredCall) && callDevice != 0
        Effect.SPEAKER -> speakerSupported && mediaOnly && !internetCall && !cellular &&
            mediaMax == 30 && mediaVolume == mediaMax
    }
}

// A recorded request means we owe the HAL a reset. It is never a saved auto-enable setting.
internal interface AudioRequests {
    fun get(effect: Effect): Int
    fun save(effect: Effect, level: Int): Boolean
}

internal class DashAudioPolicy(
    private val requests: AudioRequests,
    private val readDual: () -> Boolean? = { null },
    private val send: (String) -> Boolean,
) {
    private var callDevice = 0
    private val resetDue = mutableSetOf<Effect>()
    fun level(effect: Effect) = requests.get(effect)
    fun hasPending() = resetDue.isNotEmpty()
    fun restoreDual(route: AudioRoute) = reset(Effect.DUAL, route)
    fun pending(effect: Effect) = effect in resetDue
    fun hasRequests() = Effect.values().any { level(it) != 0 }

    // For dual mic, remember which original value must be restored, even across a restart.
    // 1 = switched on from off, 2 = switched off from on. Never guess a modem setting.
    private fun dualChange(wanted: Boolean, route: AudioRoute): Boolean {
        val previous = level(Effect.DUAL)
        if (pending(Effect.DUAL)) return reset(Effect.DUAL, route)
        if (!route.allows(Effect.DUAL) || resetDue.isNotEmpty()) return false
        val actual = readDual() ?: return false
        if (actual != route.dualMic) return false
        if (wanted == actual) return true
        if (previous != 0) return reset(Effect.DUAL, route)
        if (!requests.save(Effect.DUAL, if (wanted) 1 else 2)) return false
        callDevice = route.callDevice
        if (writeDual(wanted)) return true
        reset(Effect.DUAL, route)
        return false
    }

    private fun writeDual(value: Boolean) =
        send("Enable_Dual_Mic_Setting=" + if (value) "1" else "0") && readDual() == value

    fun change(effect: Effect, level: Int, route: AudioRoute): Boolean {
        if (effect == Effect.DUAL) return level in 0..1 && dualChange(level == 1, route)
        if (level == 0) return reset(effect, route)
        if (level !in 1..(if (effect == Effect.SPEAKER) 2 else 1) ||
            !route.allows(effect) || resetDue.isNotEmpty()) return false
        if (level == 2 && this.level(effect) == 0) return false
        if (this.level(effect) == level) return true
        if (!requests.save(effect, level)) return false
        if (effect != Effect.SPEAKER) callDevice = route.callDevice
        if (send(command(effect, level, route))) return true
        // A failed request can be partially applied. Explicitly return to normal.
        reset(effect, route)
        return false
    }

    fun reconcile(route: AudioRoute, clear: Boolean = false) {
        for (effect in Effect.values()) {
            if (level(effect) == 0) continue
            if (clear || pending(effect) || !route.allows(effect) ||
                (effect != Effect.SPEAKER && route.callDevice != callDevice)) {
                reset(effect, route)
            }
        }
    }

    private fun reset(effect: Effect, route: AudioRoute): Boolean {
        if (level(effect) == 0) return true
        resetDue.add(effect)
        val success = if (effect == Effect.DUAL) {
            val original = level(effect) == 2
            val now = readDual() ?: return false
            now == original || writeDual(original)
        } else send(command(effect, 0, route))
        if (!success || !requests.save(effect, 0)) return false
        resetDue.remove(effect)
        return true
    }

    private fun command(effect: Effect, level: Int, route: AudioRoute): String = when (effect) {
        Effect.DUAL -> error("Dual mic requires verified readback")
        Effect.CALL -> if (level == 0) "CustInfo=false" else "CustInfo=super_voice"
        Effect.MIC -> "fluence_tx_ns_enable=" + effect.checked(level)
        Effect.LISTEN -> "forte_rx_css_enable=" + effect.checked(level)
        Effect.SPEAKER -> {
            // Stock media steps are 30. Xiaomi's two extra grades use HAL indices 16 and 17.
            val index = if (level == 0) route.mediaVolume.coerceIn(0, 30) / 2 else 15 + level
            // MTK consumes this pair. Playback lifecycle belongs to the actual output in APM.
            "SpkVolIdx=$index;SuperStream=3"
        }
    }
}

internal fun parseDualMic(support: String?, state: String?): Boolean? {
    if (support != "MTK_DUAL_MIC_SUPPORT=true") return null
    return when (state) {
        "Get_Dual_Mic_Setting=1" -> true
        "Get_Dual_Mic_Setting=0" -> false
        else -> null
    }
}
