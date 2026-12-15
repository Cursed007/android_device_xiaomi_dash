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
    // R12 persisted 1 for its speakerphone switch. It must never opt in the earpiece.
    val ear = cell.copy(speakerCall = false, earpieceCall = true, callDevice = 1)
    for (setting in listOf(-1, 0, 1, 2, 3, 4, Int.MAX_VALUE)) {
        prefs["dash_call_boost"] = setting
        val saved = stored()
        check(SoundControl.CALL.selected(saved) == if (setting in 0..3) setting else 0)
        check(plan(cell, saved).callBoost == (setting == 1 || setting == 3))
        check(plan(ear, saved).callBoost == (setting == 2 || setting == 3))
        for (local in listOf(cell, ear)) {
            for (unsafe in listOf(local.copy(callAtMax = false), local.copy(callDevice = 0),
                local.copy(cellularMode = false), local.copy(cellular = false),
                local.copy(internetCall = true), local.copy(phoneRoute = false),
                local.copy(speakerCall = false, earpieceCall = false),
                local.copy(speakerCall = true, earpieceCall = true),
                local.copy(callBoostSupported = false))) {
                check(!plan(unsafe, saved).callBoost)
            }
        }
        check(!plan(voip, saved).callBoost)
    }
    val sent = mutableListOf<String>()
    val journal = mutableMapOf<Effect, Int>()
    val policy = DashAudioPolicy(object : AudioRequests {
        override fun get(effect: Effect) = journal[effect] ?: 0
        override fun save(effect: Effect, level: Int): Boolean {
            journal[effect] = level
            return true
        }
    }) { sent.add(it) }
    fun update(route: AudioRoute, setting: Int) {
        policy.reconcile(route)
        val level = if (plan(route, mapOf(Choice.CALL to setting)).callBoost) 1 else 0
        if (policy.level(Effect.CALL) != level) check(policy.change(Effect.CALL, level, route))
    }
    val on = "CustInfo=super_voice"
    val off = "CustInfo=false"
    update(cell, 1)
    update(ear, 1)
    check(sent == listOf(on, off))
    update(ear, 2)
    update(ear, 2)
    update(ear.copy(callAtMax = false), 2)
    check(sent == listOf(on, off, on, off))
    sent.clear()
    update(ear, 3)
    update(cell, 3)
    update(ear, 3)
    update(AudioRoute(), 3)
    check(sent == listOf(on, off, on, off, on, off))
    check(!policy.hasRequests())
    println("PASS independent call routes, R12 migration, invalid values, reset on volume, route and hang-up")
    println("PASS four controls, defaults, legacy overrides, persistence mapping, all levels and route guards")
}
