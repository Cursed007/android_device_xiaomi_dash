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
import android.os.ServiceManager
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.android.internal.telecom.ITelecomService
import java.util.concurrent.Executor

import android.app.ActivityManager
import android.media.MediaRecorder
import android.os.UserHandle
import com.xiaomi.settings.R

internal data class AudioState(
    val values: Map<Choice, Int>,
    val status: Map<Choice, Int>,
    val owner: Boolean,
    val saveError: Boolean,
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
    // Do not silently re-enable boosts selected on a seven-control test build.
    // Keep the existing, separate driver reset journal for upgrade recovery.
    private val saved = context.createDeviceProtectedStorageContext()
        .getSharedPreferences("dash_audio_choices_v2", Context.MODE_PRIVATE)
    private val effects = SessionEffects()
    private fun readChoices() = loadSoundChoices { saved.getInt(it, 0) }
    private var values = readChoices()
    private val voice = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).build()
    @Volatile private var visible = false
    private var shuttingDown = false
    private var watching: Boolean? = null
    private var lastBlock = ""
    private var retryMs = 1000L
    private var routeRetries = 0
    private val retry = Runnable { refresh() }

    init {
        if (UserHandle.myUserId() == UserHandle.USER_SYSTEM) worker.post {
            // Restore any outstanding driver overrides before applying saved choices.
            if (policy.hasRequests()) policy.reconcile(AudioRoute(), true)
            refresh()
        }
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

    private fun owner() = UserHandle.myUserId() == UserHandle.USER_SYSTEM &&
        ActivityManager.getCurrentUser() == UserHandle.USER_SYSTEM

    fun save(control: SoundControl, value: Int) {
        worker.post {
            if (!owner() || value !in 0..control.max) return@post
            val success = saved.edit().putInt(control.key, value).commit()
            if (success) values = readChoices()
            refresh(saveError = !success)
        }
    }

    private fun speakerSession(): Int {
        val players = audio.activePlaybackConfigurations.filter {
            it.isActive && it.audioAttributes.usage == AudioAttributes.USAGE_MEDIA
        }
        val session = players.map { it.sessionId }.distinct().singleOrNull() ?: return 0
        if (session <= 0 || players.any { UserHandle.getUserId(it.clientUid) != UserHandle.USER_SYSTEM }) return 0
        val outputs = players.map { config -> config.audioDeviceInfos.map { it.type } }
        val external = outputs.any { it.isEmpty() } &&
            audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
                it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER &&
                    it.type != AudioDeviceInfo.TYPE_BUILTIN_EARPIECE &&
                    it.type != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE &&
                    it.type != AudioDeviceInfo.TYPE_TELEPHONY
            }
        return if (speakerPlayback(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            audio.getAudioDevicesForAttributes(media).map { it.type }, outputs, external)
        ) session else 0
    }

    private fun readDualMic(): Boolean? = runCatching {
        val support = AudioSystem.getParameters("MTK_DUAL_MIC_SUPPORT")
        if (support != "MTK_DUAL_MIC_SUPPORT=true") return null
        parseDualMic(support, AudioSystem.getParameters("Get_Dual_Mic_Setting"))
    }.getOrNull()

    private fun block(reason: String): Boolean {
        if (reason != lastBlock) Log.i("DashAudio", "Cellular control paused: $reason")
        lastBlock = reason
        return false
    }

    private var lastSignal: String? = null

    private fun regularCall(cellMode: Boolean): Boolean {
        // TelecomManager masks a failed emergency query as false. Check the service directly.
        val telecom by lazy {
            ITelecomService.Stub.asInterface(ServiceManager.checkService(Context.TELECOM_SERVICE))
        }
        val signal = try {
            cellularSignal(cellMode, offHook = {
                val phone = context.getSystemService(TelephonyManager::class.java)
                val sims = context.getSystemService(SubscriptionManager::class.java)
                phone != null && sims?.activeSubscriptionInfoList.orEmpty().any {
                    phone.createForSubscriptionId(it.subscriptionId).callStateForSubscription ==
                        TelephonyManager.CALL_STATE_OFFHOOK
                }
            }, managed = {
                telecom?.isInManagedCall(context.opPackageName, context.attributionTag) == true
            }, emergency = { telecom?.isInEmergencyCall })
        } catch (_: LinkageError) {
            // A platform API mismatch must never enable call processing.
            null
        }
        if (signal != lastSignal) {
            lastSignal = signal
            if (signal != null) Log.i("DashAudio", "Cellular source: $signal")
        }
        if (cellMode && signal == null) return block("ordinary call not confirmed")
        return signal != null
    }

    private fun route(): AudioRoute {
        val mode = audio.mode
        val call = mode == AudioManager.MODE_IN_COMMUNICATION
        val cellMode = mode == AudioManager.MODE_IN_CALL
        val cellular = regularCall(cellMode)
        val device = if (call || cellular) audio.communicationDevice else null
        // Some modem-managed calls supply only a policy route. Never infer speakerphone
        // from volume, and never replace a known external device with a fallback.
        val output = device ?: if (cellular) {
            audio.getAudioDevicesForAttributes(voice).singleOrNull()
        } else null
        val speaker = output?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val earpiece = output?.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE
        val local = speaker || earpiece
        val input = if (call && local) audio.activeRecordingConfigurations
            .filterNot { it.isClientSilenced }.singleOrNull() else null
        val builtIn = input != null && input.clientAudioSource == MediaRecorder.AudioSource.VOICE_COMMUNICATION &&
            input.audioDevice?.type == AudioDeviceInfo.TYPE_BUILTIN_MIC &&
            UserHandle.getUserId(input.clientUid) == UserHandle.USER_SYSTEM
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val volume = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        val playback = if (mode == AudioManager.MODE_NORMAL && volume > 0 &&
            !audio.isStreamMute(AudioManager.STREAM_MUSIC) && audio.isMusicActive &&
            values[Choice.SPEAKER] == 1) speakerSession() else 0
        val dual = if (cellular && local) readDualMic() else null
        if (cellular) {
            when {
                !local || (output?.id ?: 0) == 0 -> block("no confirmed built-in call device")
                dual == null -> block("no dual mic readback")
                else -> lastBlock = ""
            }
        } else if (!cellMode) lastBlock = ""
        return AudioRoute(
            cellularMode = cellMode, cellular = cellular, phoneRoute = local,
            callAtMax = cellular && !audio.isStreamMute(AudioManager.STREAM_VOICE_CALL) &&
                audio.getStreamVolume(AudioManager.STREAM_VOICE_CALL) ==
                audio.getStreamMaxVolume(AudioManager.STREAM_VOICE_CALL),
            callBoostSupported = SystemProperties.getInt("ro.vendor.audio.volume.boost.supportMtk", 0) == 15,
            dualMic = dual, internetCall = call, phoneMic = builtIn,
            micSession = if (builtIn) input!!.clientAudioSessionId else 0,
            callDevice = output?.id ?: 0, speakerCall = speaker, earpieceCall = earpiece,
            mediaOnly = playback > 0, mediaSession = playback, mediaVolume = volume, mediaMax = max,
            micSupported = SystemProperties.getBoolean("ro.vendor.audio.meeting.mode", false) &&
                SystemProperties.getInt("ro.vendor.audio.meeting.mode.type", 0) == 2,
            listenSupported = SystemProperties.getBoolean("ro.vendor.audio.rx.css", false) &&
                SystemProperties.getInt("ro.vendor.audio.meeting.mode", 0) == 1,
            speakerSupported = SystemProperties.getBoolean("ro.vendor.audio.supervolume.support", false)
        )
    }

    private fun refresh(clear: Boolean = false, saveError: Boolean = false) {
        worker.removeCallbacks(retry)
        val ready = watching ?: runCatching { watch() }.onFailure {
            Log.w("DashAudio", "Audio callbacks unavailable", it)
        }.isSuccess.also { watching = it }
        val owner = runCatching { owner() }.getOrDefault(false)
        val enabled = ready && owner && !clear && !shuttingDown
        val needed = visible || policy.hasRequests() || values.any { (key, value) ->
            key != Choice.GRADE && value != 0
        }
        val current = if (enabled && needed) runCatching { route() }.onFailure {
            Log.w("DashAudio", "Audio route unavailable: " + it.javaClass.simpleName)
        }.getOrNull() else null
        val route = current ?: AudioRoute()
        policy.reconcile(route, current == null)
        val target = plan(route, values)
        val status = mutableMapOf<Choice, Int>()
        fun apply(effect: Effect, value: Int, choice: Choice) {
            if (policy.level(effect) == value) return
            if (!policy.change(effect, value, route)) status[choice] = R.string.dash_audio_stopped
        }
        // Drop the previous path before entering a new one. Never layer two preset gains.
        if (target.xiaomiGrade == 0) apply(Effect.SPEAKER, 0, Choice.SPEAKER)
        val safe = if (policy.hasPending()) SoundPlan() else target
        val failed = effects.apply(safe)
        if (safe.suppression > 0 && Choice.MIC !in failed && route.micSupported) {
            apply(Effect.MIC, 1, Choice.MIC)
        } else apply(Effect.MIC, 0, Choice.MIC)
        apply(Effect.LISTEN, if (safe.listen) 1 else 0, Choice.LISTEN)
        apply(Effect.CALL, if (safe.callBoost) 1 else 0, Choice.CALL)
        if (safe.dual != null && route.dualMic != safe.dual) {
            if (!policy.change(Effect.DUAL, if (safe.dual) 1 else 0, route)) {
                status[Choice.DUAL] = R.string.dash_audio_stopped
            }
        } else if (safe.dual == null && policy.level(Effect.DUAL) != 0) {
            policy.restoreDual(route)
        }
        if (safe.xiaomiGrade > 0) {
            if (safe.xiaomiGrade == 2 && policy.level(Effect.SPEAKER) == 0) {
                apply(Effect.SPEAKER, 1, Choice.SPEAKER)
            }
            if (Choice.SPEAKER !in status) apply(Effect.SPEAKER, safe.xiaomiGrade, Choice.SPEAKER)
        }
        for (key in failed) status[key] = R.string.dash_audio_stopped
        val settling = route.cellularMode && (!route.cellular || route.callDevice == 0 || route.dualMic == null)
        if (!settling) routeRetries = 0
        val pending = policy.hasPending()
        if (!shuttingDown && (pending || (enabled && (policy.hasRequests() || route.micSession > 0 ||
            route.mediaSession > 0 || (route.cellularMode && needed) || (current == null && needed))))) {
            val delay = when {
                pending -> retryMs
                settling && routeRetries++ < 4 -> 500L
                else -> 2000L
            }
            worker.postDelayed(retry, delay)
        }
        retryMs = if (pending) (retryMs * 2).coerceAtMost(30000L) else 1000L
        if (!visible) return
        val dual = if (route.dualMic != null) readDualMic() else null
        for (key in Choice.values()) {
            status[key] = when {
                !owner -> R.string.dash_audio_owner
                pending -> R.string.dash_audio_retry
                !ready || current == null -> R.string.dash_audio_unavailable
                key in status -> status.getValue(key)
                key == Choice.MIC && safe.suppression > 0 ||
                    key == Choice.GAIN && safe.gain > 0 ||
                    key == Choice.SPEAKER && safe.gainMb > 0 -> R.string.dash_audio_active
                key == Choice.CALL && safe.callBoost || key == Choice.LISTEN && safe.listen ||
                    key == Choice.SPEAKER && safe.xiaomiGrade > 0 -> R.string.dash_audio_unconfirmed
                key == Choice.DUAL && dual != null -> if (dual) R.string.dash_audio_on else R.string.dash_audio_off
                (key == Choice.CALL || key == Choice.DUAL) && route.cellularMode && !route.cellular ->
                    R.string.dash_audio_call_unknown
                (key == Choice.CALL || key == Choice.DUAL) && route.cellular &&
                    (!route.phoneRoute || route.callDevice == 0) -> R.string.dash_audio_call_route
                key == Choice.DUAL && route.cellular -> R.string.dash_audio_dual_unknown
                key == Choice.DUAL -> R.string.dash_audio_wait_call
                key == Choice.CALL -> R.string.dash_audio_wait_call_boost
                key == Choice.SPEAKER && values.getValue(Choice.GRADE) >= 3 -> R.string.dash_audio_wait_xiaomi
                key == Choice.SPEAKER -> R.string.dash_audio_wait_media
                key == Choice.LISTEN && !route.listenSupported -> R.string.dash_audio_stopped
                key == Choice.LISTEN -> R.string.dash_audio_wait_output
                values[key] == 0 -> R.string.dash_audio_default
                else -> R.string.dash_audio_voip
            }
        }
        val state = AudioState(values.toMap(), status, owner, saveError)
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
            addAction(Intent.ACTION_USER_UNLOCKED)
            addAction(Intent.ACTION_BOOT_COMPLETED)
        }
        context.registerReceiver(object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SHUTDOWN) shuttingDown = true
                val clear = intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY ||
                    intent.action == Intent.ACTION_USER_SWITCHED
                refresh(clear = clear)
                if (clear) worker.postDelayed(retry, 750)
            }
        }, filter, null, worker, Context.RECEIVER_NOT_EXPORTED)
    }
}
