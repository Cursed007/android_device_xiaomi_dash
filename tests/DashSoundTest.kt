// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.audio

// Run with SoundPlan.kt and DashAudioPolicy.kt on the host JVM.
fun main() {
    check(SoundControl.values().map { it.key } == listOf(
        "dash_mic_cleanup", "dash_speaker_enhancement", "dash_listen_cleanup", "dash_call_boost"
    ))
    val music = AudioRoute(mediaSession = 7, mediaOnly = true, speakerSupported = true,
        mediaMax = 30, mediaVolume = 30)
    val voip = AudioRoute(internetCall = true, callDevice = 2, phoneMic = true,
        micSession = 11, speakerCall = true, listenSupported = true)
    val cell = AudioRoute(cellular = true, cellularMode = true, phoneRoute = true,
        speakerCall = true, callAtMax = true, callDevice = 2, callBoostSupported = true, dualMic = true)
    val prefs = mutableMapOf<String, Int>("dash_dual_mic" to 1, "dash_auto_gain" to 2,
        "dash_speaker_boost" to 1, "dash_speaker_grade" to 4)
    fun stored() = loadSoundChoices { prefs[it] ?: 0 }
    check(SoundControl.values().all { it.selected(stored()) == 0 })
    check(plan(music, stored()) == SoundPlan())
    check(plan(cell, stored()) == SoundPlan())
    check(plan(voip, stored()).let { !it.listen && it.gain == 0 && it.suppression == 0 })
    for (level in -1..6) {
        prefs["dash_speaker_enhancement"] = level
        val use = if (level in 1..5) level else 0
        check(SoundControl.SPEAKER.selected(stored()) == use)
        val target = plan(music, stored())
        check(target.gainMb == listOf(0, 150, 300, 450, 0, 0)[use])
        check(target.xiaomiGrade == listOf(0, 0, 0, 0, 1, 2)[use])
        check(plan(music.copy(mediaVolume = 29), stored()).xiaomiGrade == 0)
        check(plan(music.copy(speakerSupported = false), stored()).xiaomiGrade == 0)
        check(plan(music.copy(mediaOnly = false), stored()) == SoundPlan())
        check(plan(music.copy(cellularMode = true), stored()) == SoundPlan())
    }
    prefs["dash_call_boost"] = 1
    prefs["dash_listen_cleanup"] = 1
    for (level in 0..4) {
        prefs["dash_mic_cleanup"] = level
        check(plan(voip, stored()) == SoundPlan(captureSession = 11, suppression = level, listen = true))
        check(!plan(voip.copy(speakerCall = false), stored()).listen)
        check(plan(cell, stored()) == SoundPlan(callBoost = true))
        check(plan(cell.copy(speakerCall = false), stored()) == SoundPlan())
        check(plan(cell.copy(callAtMax = false), stored()) == SoundPlan())
        check(plan(cell.copy(cellular = false), stored()) == SoundPlan())
    }
    println("PASS four controls, defaults, legacy overrides, persistence mapping, all levels and route guards")
}
