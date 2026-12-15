// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.audio

// Saved choices are separate from the crash-recovery journal in DashAudioPolicy.
internal enum class Choice(val key: String, val max: Int) {
    MIC("dash_mic_cleanup", 4),
    GAIN("dash_auto_gain", 2),
    LISTEN("dash_listen_cleanup", 1),
    SPEAKER("dash_speaker_boost", 1),
    GRADE("dash_speaker_grade", 4),
    DUAL("dash_dual_mic", 2),
    CALL("dash_call_boost", 1);

    fun valid(value: Int) = if (value in 0..max) value else 0
}

internal data class SoundPlan(
    val captureSession: Int = 0,
    val suppression: Int = 0,
    val gain: Int = 0,
    val listen: Boolean = false,
    val dual: Boolean? = null,
    val callBoost: Boolean = false,
    val playbackSession: Int = 0,
    val gainMb: Int = 0,
    val xiaomiGrade: Int = 0,
)

internal fun plan(route: AudioRoute, prefs: Map<Choice, Int>): SoundPlan {
    fun value(c: Choice) = c.valid(prefs[c] ?: 0)
    val mic = route.micSession > 0 && route.phoneMic && route.internetCall &&
        route.callDevice != 0 && !route.cellularMode
    val media = value(Choice.SPEAKER) == 1 && route.mediaSession > 0 && route.mediaOnly &&
        !route.cellularMode && !route.cellular && !route.internetCall
    val grade = value(Choice.GRADE)
    return SoundPlan(
        captureSession = if (mic) route.micSession else 0,
        suppression = if (mic) value(Choice.MIC) else 0,
        gain = if (mic) value(Choice.GAIN) else 0,
        listen = value(Choice.LISTEN) == 1 && route.speakerCall &&
            !route.cellularMode && route.allows(Effect.LISTEN),
        dual = if (value(Choice.DUAL) != 0 && route.allows(Effect.DUAL))
            value(Choice.DUAL) == 2 else null,
        callBoost = value(Choice.CALL) == 1 && route.speakerCall && route.allows(Effect.CALL),
        playbackSession = if (media) route.mediaSession else 0,
        gainMb = if (media && grade < 3) (grade + 1) * 150 else 0,
        xiaomiGrade = if (media && grade >= 3 && route.allows(Effect.SPEAKER)) grade - 2 else 0,
    )
}

// MODE_IN_CALL is necessary but does not establish an ordinary call on its own.
// Obtain emergency status last. A missing or failed service must never count as "false".
internal fun cellularSignal(
    inCallMode: Boolean,
    offHook: () -> Boolean,
    managed: () -> Boolean,
    emergency: () -> Boolean?,
): String? {
    if (!inCallMode) return null
    val signal = when {
        try { offHook() } catch (_: Exception) { false } -> "modem"
        try { managed() } catch (_: Exception) { false } -> "managed"
        else -> return null
    }
    return try {
        signal.takeIf { emergency() == false }
    } catch (_: Exception) {
        null
    }
}
