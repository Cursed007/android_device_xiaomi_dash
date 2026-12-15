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
    CALL("dash_call_boost", 3);

    fun valid(value: Int) = if (value in 0..max) value else 0
}

// The menu stores one value per control. The audio engine expects a separate
// speaker enable flag and zero-based grade. Never load hidden debug overrides.
internal enum class SoundControl(val choice: Choice, val key: String = choice.key, val max: Int = choice.max) {
    MIC(Choice.MIC),
    SPEAKER(Choice.SPEAKER, "dash_speaker_enhancement", Choice.GRADE.max + 1),
    LISTEN(Choice.LISTEN),
    CALL(Choice.CALL);

    fun selected(values: Map<Choice, Int>): Int {
        val level = values.getValue(choice)
        return if (this == SPEAKER && level == 1) values.getValue(Choice.GRADE) + 1 else level
    }
}

internal fun loadSoundChoices(read: (String) -> Int): Map<Choice, Int> {
    val values = Choice.values().associateWith { 0 }.toMutableMap()
    for (control in SoundControl.values()) {
        val value = read(control.key).takeIf { it in 0..control.max } ?: 0
        if (control == SoundControl.SPEAKER) {
            values[Choice.SPEAKER] = if (value == 0) 0 else 1
            values[Choice.GRADE] = (value - 1).coerceAtLeast(0)
        } else {
            values[control.choice] = value
        }
    }
    return values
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

// R12 used 0 and 1 for off and speakerphone. A saved 1 never opts in the earpiece.
private fun AudioRoute.boostSelected(selection: Int): Boolean {
    if (!cellularMode || !allows(Effect.CALL) || speakerCall == earpieceCall) return false
    return when (selection) {
        1 -> speakerCall
        2 -> earpieceCall
        3 -> true
        else -> false
    }
}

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
        callBoost = route.boostSelected(value(Choice.CALL)),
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
