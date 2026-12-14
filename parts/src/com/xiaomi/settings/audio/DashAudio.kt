// SPDX-License-Identifier: Apache-2.0
package com.xiaomi.settings.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.AudioRecordingConfiguration
import android.media.AudioSystem
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemProperties
import android.util.Log
import android.telecom.TelecomManager
import java.util.concurrent.Executor

internal data class AudioState(
    val route: AudioRoute,
    val levels: Map<Effect, Int>,
    val pending: Set<Effect>,
    val rejected: Boolean,
)

internal class DashAudio(private val context: Context) {
    private val audio by lazy { context.getSystemService(AudioManager::class.java)!! }
    private val store = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("dash_audio_resets", Context.MODE_PRIVATE)
    private val worker by lazy { Handler(HandlerThread("DashAudio").apply { start() }.looper) }
    private val executor = Executor { worker.post(it) }
    private val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
    private val policy = DashAudioPolicy(object : AudioRequests {
        override fun get(effect: Effect) = store.getInt(effect.key, 0)
        override fun save(effect: Effect, level: Int) =
            store.edit().putInt(effect.key, level).commit()
    }, ::readDualMic) { command ->
        runCatching { AudioSystem.setParameters(command) == 0 }.getOrDefault(false)
    }
    private val observers = mutableSetOf<(AudioState) -> Unit>()
    @Volatile private var visible = false
    private var watching: Boolean? = null
    private var retryMs = 1000L

    init {
        if (policy.hasRequests()) worker.post { refresh(clear = true) }
    }

    fun observe(listener: (AudioState) -> Unit) {
        observers.add(listener)
        visible = true
        worker.post { refresh() }
    }

    fun remove(listener: (AudioState) -> Unit) {
        observers.remove(listener)
        visible = observers.isNotEmpty()
    }

    fun request(effect: Effect, level: Int) {
        worker.post { refresh(effect, level) }
    }

    private fun speakerPlaybackActive(): Boolean {
        val players = audio.activePlaybackConfigurations.filter {
            it.isActive && it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
        }.map { config -> config.audioDeviceInfos.map { it.type } }
        val external = players.any { it.isEmpty() } &&
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER &&
                    it.type != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE &&
                    it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE &&
                    it.type != AudioDeviceInfo.TYPE_TELEPHONY
            }
        return speakerPlayback(
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            audio.getAudioDevicesForAttributes(media).map { it.type },
            players,
            external,
        )
    }

    private fun readDualMic(): Boolean? = runCatching {
        val support = AudioSystem.getParameters("MTK_DUAL_MIC_SUPPORT")
        if (support != "MTK_DUAL_MIC_SUPPORT=true") return null
        parseDualMic(support, AudioSystem.getParameters("Get_Dual_Mic_Setting"))
    }.getOrNull()

    private fun route(): AudioRoute {
        val mode = audio.mode
        val call = mode == AudioManager.MODE_IN_COMMUNICATION
        val cellular = mode == AudioManager.MODE_IN_CALL && runCatching {
            val telecom = context.getSystemService(TelecomManager::class.java)
            telecom != null && telecom.isInCall && !telecom.isInEmergencyCall
        }.getOrDefault(false)
        val device = if (call || cellular) audio.communicationDevice else null
        val speaker = device?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val handset = device?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        val inputs = if (call) audio.activeRecordingConfigurations.filterNot { it.isClientSilenced }
            else emptyList()
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val mediaOnly = mode == AudioManager.MODE_NORMAL && volume == max &&
            !audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.isMusicActive &&
            speakerPlaybackActive()
        return AudioRoute(
            cellular = cellular,
            phoneRoute = handset || speaker,
            callAtMax = cellular && !audio.isStreamMute(AudioManager.STREAM_VOICE_CALL) &&
                audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) ==
                audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL),
            callBoostSupported = SystemProperties.getInt("ro.vendor.audio.volume.boost.supportMtk", 0) == 15,
            dualMic = if (cellular && (handset || speaker)) readDualMic() else null,
            internetCall = call,
            phoneMic = (handset || speaker) && inputs.isNotEmpty() &&
                inputs.all { it.audioDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_MIC },
            callDevice = device?.id ?: 0,
            speakerCall = speaker,
            wiredCall = device?.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                device?.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            mediaOnly = mediaOnly,
            mediaVolume = volume,
            mediaMax = max,
            micSupported = SystemProperties.getBoolean("ro.vendor.audio.meeting.mode", false) &&
                SystemProperties.getInt("ro.vendor.audio.meeting.mode.type", 0) == 2,
            listenSupported = SystemProperties.getBoolean("ro.vendor.audio.rx.css", false),
            speakerSupported = SystemProperties.getBoolean("ro.vendor.audio.supervolume.support", false)
        )
    }

    private val retry = Runnable { refresh() }
    private fun refresh(effect: Effect? = null, level: Int = 0, clear: Boolean = false) {
        worker.removeCallbacks(retry)
        if (!visible && effect == null && !policy.hasRequests()) return
        val ready = watching ?: runCatching { watch() }.onFailure {
            Log.w("DashAudio", "Audio callbacks unavailable", it)
        }.isSuccess.also { watching = it }
        val current = runCatching { route() }.getOrDefault(AudioRoute())
        policy.reconcile(current, clear || !ready)
        val rejected = effect != null && ((!ready && level != 0) ||
            !policy.change(effect, level, current))
        if (policy.hasRequests()) {
            val retryReset = Effect.values().any { policy.pending(it) }
            worker.postDelayed(retry, if (retryReset) retryMs else 2000L)
            retryMs = if (retryReset) (retryMs * 2).coerceAtMost(30000L) else 1000L
        }
        if (!visible) return
        val actual = if (effect == Effect.DUAL || current.dualMic != null) {
            current.copy(dualMic = if (current.cellular && current.phoneRoute) readDualMic() else null)
        } else current
        val state = AudioState(actual, Effect.values().associateWith(policy::level),
            Effect.values().filter(policy::pending).toSet(), rejected)
        context.mainExecutor.execute { observers.toList().forEach { it(state) } }
    }

    private fun watch() {
        audio.addOnModeChangedListener(executor) { refresh() }
        audio.addOnCommunicationDeviceChangedListener(executor) { refresh() }
        audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) = refresh()
            override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) = refresh()
        }, worker)
        audio.registerAudioPlaybackCallback(object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) = refresh()
        }, worker)
        audio.registerAudioRecordingCallback(object : AudioManager.AudioRecordingCallback() {
            override fun onRecordingConfigChanged(configs: List<AudioRecordingConfiguration>) = refresh()
        }, worker)
        val filter = IntentFilter().apply {
            addAction(AudioManager.VOLUME_CHANGED_ACTION)
            addAction(AudioManager.STREAM_MUTE_CHANGED_ACTION)
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(Intent.ACTION_USER_SWITCHED)
            addAction(Intent.ACTION_SHUTDOWN)
        }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                refresh(clear = intent.action != AudioManager.VOLUME_CHANGED_ACTION &&
                    intent.action != AudioManager.STREAM_MUTE_CHANGED_ACTION)
            }
        }, filter, null, worker, Context.RECEIVER_NOT_EXPORTED)
    }
}
