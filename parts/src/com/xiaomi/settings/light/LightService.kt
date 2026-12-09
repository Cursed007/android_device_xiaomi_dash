/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package com.xiaomi.settings.light

import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Service
import android.app.AppOpsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.database.ContentObserver
import android.graphics.Color
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.audiofx.Visualizer
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserHandle
import android.provider.Settings
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import androidx.preference.PreferenceManager
import com.xiaomi.settings.touch.GameState
import java.time.ZonedDateTime
import java.util.Arrays
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Back light effects service (AW21024 RGB LED).
 *
 * Priority: incoming call > camera in use > game beat > music visualizer >
 * notification pulse (deferred while rhythmic is active) > charging >
 * standalone color.
 */
class LightService : Service() {

    companion object {
        private const val TAG = "LightService"
        private val DEBUG = Log.isLoggable(TAG, Log.DEBUG)

        // Beat detector, adapted from DashDazz's BandSignal. FFT magnitudes
        // are signed 8-bit (AOSP Visualizer.cpp clamps to [-128,127] with 0
        // at rest), so they run ~0..181 and no 128 offset is needed.
        //
        // The onset gate is a rolling 1s average of the (peak-normalised)
        // bass level, not a single decaying frame value. A kick that rises
        // over several frames still clears it, and a quiet passage lowers it
        // so the next kick registers. Auto-sensitivity nudges the threshold
        // toward ~2 beats/second, and the refractory follows the detected
        // tempo instead of being a fixed number.
        private const val FFT_MAG_MAX = 181f
        // Kick band. The onset uses positive spectral flux inside this
        // range, so sustained bass and vocals do not count as beats.
        private const val KICK_LOW_HZ = 35f
        private const val KICK_HIGH_HZ = 180f
        private const val KICK_CENTER_HZ = 80f
        private const val KICK_HALF_WIDTH_HZ = 100f
        private const val BEAT_WINDOW_MS = 1000L
        private const val BEAT_GATE_FLOOR = 0.12f
        private const val PEAK_FLOOR = 0.04f
        private const val PEAK_TAU_MS = 9000f
        private const val MIN_REFRACTORY_MS = 150L
        private const val MAX_REFRACTORY_MS = 430L
        private const val AUTO_CONTROL_MS = 2000L
        private const val AUTO_WINDOW_MS = 4000L
        private const val AUTO_TARGET_BPS_MIN = 1.2f
        private const val AUTO_TARGET_BPS_MAX = 3.5f
        private const val AUTO_STEP = 0.08f
        private const val THRESHOLD_MIN = 1.05f
        private const val THRESHOLD_MAX = 1.6f
        // Bass energy -> brightness. Leave headroom for the beat spike:
        // a smooth level at the ceiling makes onsets invisible.
        private const val BRIGHT_GAIN = 0.55f
        // Time-based smoothing: the capture rate can vary between devices,
        // so a fixed per-frame factor made the pulse faster or slower with
        // the frame rate. These are tau values in milliseconds.
        private const val ATTACK_MS = 40f
        private const val RELEASE_MS = 260f
        private const val BEAT_FLASH = 0.45f
        private const val BEAT_FLASH_DECAY_MS = 260f
        private const val VISUALIZER_MAX = 255f
        // Gradient colour: each onset advances the target hue, then the
        // rendered hue eases toward it instead of jumping.
        private const val BEAT_HUE_STEP = 45f
        private const val BEAT_HUE_TAU_MS = 220f
        // Track skips and lockscreen transport changes briefly leave the
        // controller in BUFFERING/IDLE. Do not tear the visualizer down on
        // that blip; confirm the stop after this grace period.
        private const val MUSIC_STOP_GRACE_MS = 4000L
        // If the global Visualizer goes silent without releasing, restart it.
        private const val VIZ_STALE_MS = 2500L
        private const val PULSE_RESTART_DELAY_MS = 1500L
        private const val PULSE_RESTART_MAX_ATTEMPTS = 6

        fun isEnabled(context: Context): Boolean =
            androidx.preference.PreferenceManager.getDefaultSharedPreferences(context)
                .getBoolean("light_enable", false)

        fun start(context: Context) {
            context.startServiceAsUser(
                Intent(context, LightService::class.java),
                android.os.UserHandle.CURRENT,
            )
        }
    }

    private var telephonyManager: TelephonyManager? = null
    private var audioManager: AudioManager? = null
    private var cameraManager: CameraManager? = null
    @Volatile private var keyguardManager: KeyguardManager? = null
    private lateinit var sharedPreferences: SharedPreferences
    private var mediaSessionManager: MediaSessionManager? = null

    @Volatile private var isRinging = false
    @Volatile private var isCellRinging = false
    @Volatile private var isCameraActive = false
    @Volatile private var isMusicActive = false
    @Volatile private var isGameModeActive = false
    @Volatile private var musicStopPending = false
    @Volatile private var lastFftMs = 0L
    @Volatile private var isCharging = false
    @Volatile private var batteryPct = -1f
    @Volatile private var isServiceRunning = false
    @Volatile private var isNotificationPulsing = false
    @Volatile private var isDynamicNotification = false
    /**
     * A notification arrived while rhythmic mode owned the strip. It is held
     * rather than shown, and replayed once playback stops - the pulse window
     * has not been started yet, so the hold is not counted against it.
     */
    @Volatile private var notificationDeferred = false

    // One-shot registrations at onCreate can fail when a service binder
    // isn't published yet (locked boot) or is selinux-blocked; the
    // periodic runnable retries until each sticks.
    @Volatile private var telephonyRegistered = false
    @Volatile private var cameraRegistered = false

    private val activeCameras = mutableSetOf<String>()

    private var visualizer: Visualizer? = null
    @Volatile private var isVisualizerActive = false

    // Keep output ownership separate from FFT/beat-data callbacks during native release.
    private val effectsLock = Any()
    private var wakeLock: PowerManager.WakeLock? = null
    private var notificationDeadlineMs = 0L
    private lateinit var quietHours: RgbQuietHours
    private var quietBoundaryAlarm: AlarmManager.OnAlarmListener? = null
    private var quietClockRegistered = false

    private val quietClockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            ledHandler?.post { if (isServiceRunning) refreshQuietHours() }
        }
    }

    @Synchronized
    private fun updateQuietClockReceiver(enabled: Boolean) {
        val register = enabled && isServiceRunning
        if (register == quietClockRegistered) return
        if (register) {
            registerReceiver(quietClockReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            }, Context.RECEIVER_NOT_EXPORTED)
        } else {
            unregisterReceiver(quietClockReceiver)
        }
        quietClockRegistered = register
    }

    private fun refreshQuietHours() {
        if (!isServiceRunning) return
        val master = sharedPreferences.getBoolean("light_enable", false)
        val enabled = sharedPreferences.getBoolean(RgbQuietHours.ENABLED_KEY, false)
        val start = sharedPreferences.getInt(RgbQuietHours.START_KEY, RgbQuietHours.DEFAULT_START)
        val end = sharedPreferences.getInt(RgbQuietHours.END_KEY, RgbQuietHours.DEFAULT_END)
        updateQuietClockReceiver(master && enabled && start != end)
        quietHours.update(master, enabled, start, end)
    }

    private fun isDecorativeSuppressed(): Boolean =
        !isServiceRunning || !sharedPreferences.getBoolean("light_enable", false) ||
            !::quietHours.isInitialized || quietHours.isSuppressed()

    private fun createNotificationWakeLock(): PowerManager.WakeLock? {
        return getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "LightService:NotificationPulse")
            ?.apply {
                // One service-owned pulse window, including framework timeout release.
                setReferenceCounted(false)
            }
    }

    @Synchronized
    private fun releaseNotificationWakeLock() {
        if (wakeLock?.isHeld == true) wakeLock?.release()
    }

    /** Suppressed notifications expire here; they must never be replayed after quiet hours. */
    @Synchronized
    private fun clearNotificationPulse() {
        notificationDeadlineMs = 0L
        isNotificationPulsing = false
        isDynamicNotification = false
        notificationDeferred = false
        pulseYielded = false
        mainHandler.removeCallbacks(notificationTimeoutRunnable)
        ledHandler?.removeCallbacks(pulseRestartRunnable)
        releaseNotificationWakeLock()
    }


    private val mainHandler = Handler(Looper.getMainLooper())
    private val mainExecutor = Executor { mainHandler.post(it) }
    private val notificationTimeoutRunnable = Runnable { finishNotificationPulse() }

    @Synchronized
    private fun finishNotificationPulse() {
        // removeCallbacks cannot recall a timeout already dispatched by the main looper.
        // A renewed pulse owns a later monotonic deadline and the same binary wake lock.
        if (!isServiceRunning || !isNotificationPulsing || notificationDeferred ||
            SystemClock.elapsedRealtime() < notificationDeadlineMs) return
        notificationDeadlineMs = 0L
        isNotificationPulsing = false
        isDynamicNotification = false
        notificationDeferred = false
        postUpdateLedState()
        releaseNotificationWakeLock()
    }

    private val musicStopConfirm = Runnable {
        musicStopPending = false
        if (isMusicPlayingNow(null)) return@Runnable
        if (isMusicActive) {
            Log.i(TAG, "checkMusicState: music stayed stopped after grace")
            isMusicActive = false
            postUpdateLedState()
        }
    }

    /**
     * Effects that outrank notifications in [updateLedState]. Keyed off the
     * framework state rather than [isVisualizerActive]: during the moment
     * playback starts the visualizer is not up yet, and testing it would let
     * a notification steal the strip instead of being queued. Game mode
     * counts even when it is a static effect (no music), not just the beat.
     */
    private fun gameOwnsLed(): Boolean =
        isGameModeActive && sharedPreferences.getBoolean("light_game_mode_enable", false)

    private fun musicOwnsLed(): Boolean =
        isMusicActive && sharedPreferences.getBoolean("light_music_enable", false)

    /**
     * SystemUI Pulse only exists on the lockscreen. The LED and Pulse can
     * share the lockscreen until the player session changes; transitions
     * yield the global Visualizer through [yieldToPulseForTransition].
     */
    private fun pulseOwnsVisualizer(): Boolean {
        if (keyguardManager == null) {
            keyguardManager = getSystemService(KeyguardManager::class.java)
        }
        keyguardManager?.let { registerKeyguardListener(it) }
        if (keyguardManager?.isKeyguardLocked != true) return false
        return Settings.Secure.getIntForUser(
            contentResolver,
            "lockscreen_pulse_enabled",
            0,
            UserHandle.USER_CURRENT,
        ) != 0
    }

    @Volatile private var keyguardListenerRegistered = false
    private var pulseObserversDisposed = false

    @Synchronized
    private fun registerKeyguardListener(km: KeyguardManager) {
        if (pulseObserversDisposed || keyguardListenerRegistered) return
        keyguardListenerRegistered = runCatching {
            km.addKeyguardLockedStateListener(mainExecutor, keyguardListener)
        }.isSuccess
    }

    @Synchronized
    private fun disposePulseObservers() {
        pulseObserversDisposed = true
        runCatching { keyguardManager?.removeKeyguardLockedStateListener(keyguardListener) }
        runCatching { contentResolver.unregisterContentObserver(pulseSettingObserver) }
        keyguardListenerRegistered = false
    }

    private fun reclaimFromPulse() {
        if (!pulseYielded || isDecorativeSuppressed()) return
        pulseRestartAttempts = 0
        ledHandler?.removeCallbacks(pulseRestartRunnable)
        ledHandler?.post(pulseRestartRunnable)
    }

    private val keyguardListener = KeyguardManager.KeyguardLockedStateListener { locked ->
        if (!locked) reclaimFromPulse()
    }

    private val pulseSettingObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            if (!pulseOwnsVisualizer()) reclaimFromPulse()
        }
    }

    // Set once the LED has handed the global Visualizer to Pulse during a
    // track transition. Cleared only after our visualizer is running again.
    @Volatile private var pulseYielded = false
    private var pulseRestartAttempts = 0

    private val pulseRestartRunnable =
        object : Runnable {
            override fun run() {
                if (!pulseYielded || isDecorativeSuppressed()) return
                // Still on the lockscreen and the new track has not started:
                // keep the effect with Pulse; the PLAYING callback re-arms us.
                if (pulseOwnsVisualizer() && !isMusicPlayingNow(null)) return
                if (isVisualizerActive) {
                    pulseYielded = false
                    pulseRestartAttempts = 0
                    return
                }
                Log.i(TAG, "Music up again, reclaiming LED visualizer")
                updateLedState()
                if (isVisualizerActive) {
                    pulseYielded = false
                    pulseRestartAttempts = 0
                    Log.i(TAG, "LED visualizer reclaimed")
                } else {
                    pulseRestartAttempts++
                    if (pulseRestartAttempts < PULSE_RESTART_MAX_ATTEMPTS) {
                        ledHandler?.postDelayed(this, PULSE_RESTART_DELAY_MS)
                    } else {
                        // Pulse still owns the effect; leave the LED yielded.
                        // The poller retries as soon as Pulse lets go. If it
                        // is not Pulse, hand recovery back to the watchdog.
                        if (!pulseOwnsVisualizer()) pulseYielded = false
                        Log.w(TAG, "LED visualizer still held by Pulse")
                    }
                }
            }
        }

    private fun schedulePulseRestart() {
        if (!pulseYielded) return
        ledHandler?.removeCallbacks(pulseRestartRunnable)
        ledHandler?.postDelayed(pulseRestartRunnable, PULSE_RESTART_DELAY_MS)
    }

    /**
     * On the lockscreen Pulse and the LED can run side by side until the
     * player session changes. Release the global Visualizer for the skip,
     * let Pulse re-attach, then reclaim it once the new track is playing.
     */
    private fun yieldToPulseForTransition() {
        if (!pulseOwnsVisualizer()) return
        pulseYielded = true
        pulseRestartAttempts = 0
        ledHandler?.post { yieldVisualizerToPulse() }
    }

    private fun yieldVisualizerToPulse(): Unit = synchronized(effectsLock) {
        if (!isServiceRunning) return
        if (isVisualizerActive || visualizer != null) {
            Log.i(TAG, "Track transition: yielding LED visualizer to Pulse")
            stopVisualizer()
            LedManager.turnOff()
        }
        schedulePulseRestart()
    }

    /**
     * Owns the 5s pulse window and the wakelock for an *actively shown*
     * notification. Kept separate from [onStartCommand] so a deferred
     * notification can start its window the moment the strip frees up.
     */
    @Synchronized
    private fun startPulseWindow() {
        if (isDecorativeSuppressed()) return
        // A new pulse replaces the binary lock's timeout instead of adding another reference.
        wakeLock?.acquire(6000)
        notificationDeadlineMs = SystemClock.elapsedRealtime() + 5000L
        isNotificationPulsing = true
        mainHandler.removeCallbacks(notificationTimeoutRunnable)
        mainHandler.postDelayed(notificationTimeoutRunnable, 5000)
    }

    private var visualizerHandlerThread: HandlerThread? = null
    private var visualizerHandler: Handler? = null

    private var ledHandlerThread: HandlerThread? = null
    private var ledHandler: Handler? = null

    private val activeMediaControllers = mutableListOf<MediaController>()
    private val mediaControllersLock = Any()

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        when (key) {
            RgbQuietHours.ENABLED_KEY, RgbQuietHours.START_KEY, RgbQuietHours.END_KEY -> {
                ledHandler?.post { refreshQuietHours() }
            }
            "light_enable",
            "light_music_enable",
            "light_game_mode_enable",
            "light_charging_enable",
            "light_incoming_call_enable",
            "light_incoming_call_color",
            "light_camera_enable",
            "light_camera_color",
            "light_standalone_enable",
            "light_standalone_color",
            "light_notifications_enable",
            "light_notifications_color",
            "light_music_apps",
            "light_music_color",
            "light_game_mode_color",
            "light_game_mode_apps",
            "light_charging_color",
            "light_charging_mode",
            "light_dynamic_notifications_enable" -> {
                Log.i(TAG, "Preference changed: $key")
                if (key == "light_enable") ledHandler?.post { refreshQuietHours() }
                if (key == "light_music_enable" || key == "light_music_apps") {
                    checkMusicState()
                }
                // Game list/enable edits apply now instead of waiting for
                // the next 2s tick; the flag must be fresh before the
                // updateLedState posted below runs.
                if (key == "light_game_mode_apps" || key == "light_game_mode_enable") {
                    ledHandler?.post { refreshGameState() }
                }
                postUpdateLedState()
            }

            // Seekbars, handled apart from the branch above on purpose. Both
            // only move a scalar that the LED writers already read live, but a
            // drag reports a change per step - roughly 60/second - and each one
            // re-ran the whole ladder. That rewrote rgbcolor/repeat/period and
            // restarted the gradient ramp mid-drag, so the strip strobed and
            // the hue crawled at the drag rate instead of the set speed.
            "light_brightness", "light_gradient_speed" ->
                onLedScaleChanged(key)
        }
    }

    /**
     * Apply a brightness or gradient-speed change without re-running the
     * priority ladder.
     *
     * The ladder exists to pick *which* effect owns the strip, and neither
     * slider changes that answer - only its intensity or rate. Re-running it
     * per drag step is what made the backlight thrash.
     */
    private fun onLedScaleChanged(key: String): Unit = synchronized(effectsLock) {
        if (!isServiceRunning) return
        when (key) {
            // Read by sweepCycleMs() on every sweep tick, so it retunes live.
            "light_gradient_speed" ->
                LedManager.gradientSpeed = sharedPreferences.getInt("light_gradient_speed", 50)

            "light_brightness" -> {
                LedManager.brightnessScale = sharedPreferences.getInt("light_brightness", 100) / 100f
                LedManager.refreshBrightness()
            }
        }
    }

    private val telephonyCallback = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
        override fun onCallStateChanged(state: Int) {
            val ringing = state == TelephonyManager.CALL_STATE_RINGING
            if (ringing != isCellRinging) {
                Log.i(TAG, "Call state changed: ringing=$ringing")
                isCellRinging = ringing
                // Effective ringing is reconciled in the periodic runnable
                // (cellular OR audio-mode, the latter catching VoIP).
                postUpdateLedState()
            }
        }
    }

    private val cameraCallback = object : CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(cameraId: String) {
            super.onCameraAvailable(cameraId)
            synchronized(cameraOpLock) {
                activeCameras.remove(cameraId)
            }
            recomputeCameraActive()
        }

        override fun onCameraUnavailable(cameraId: String) {
            super.onCameraUnavailable(cameraId)
            val first = synchronized(cameraOpLock) { activeCameras.add(cameraId) && activeCameras.size == 1 }
            if (first) Log.i(TAG, "Camera in use: $cameraId")
            recomputeCameraActive()
        }
    }

    // AppOps camera-use watch: the primary trigger. AvailabilityCallback
    // dispatch to app processes is broken on this cameraservice (registered
    // listener, busy camera, zero events), while AppOps active-state flows
    // through system_server and fires for front and back alike.
    private val cameraOpLock = Any()
    private val cameraOpUsers = mutableSetOf<String>()
    private var appOpsManager: AppOpsManager? = null
    @Volatile private var cameraOpWatching = false

    private val cameraOpListener = AppOpsManager.OnOpActiveChangedListener { op, uid, packageName, active ->
        if (op != AppOpsManager.OPSTR_CAMERA) return@OnOpActiveChangedListener
        val key = "$uid:${packageName ?: "?"}"
        synchronized(cameraOpLock) {
            if (active) cameraOpUsers.add(key) else cameraOpUsers.remove(key)
        }
        if (active) Log.i(TAG, "Camera op active: $key")
        recomputeCameraActive()
    }

    private fun recomputeCameraActive() {
        val active = synchronized(cameraOpLock) { activeCameras.isNotEmpty() || cameraOpUsers.isNotEmpty() }
        if (active != isCameraActive) {
            Log.i(TAG, "Camera active changed from $isCameraActive to $active")
            isCameraActive = active
            postUpdateLedState()
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val isCurrentlyCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL

            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            val pct = if (level >= 0 && scale > 0) level * 100 / scale.toFloat() else -1f

            // Battery broadcasts fire on every level/temperature shift;
            // skip the full re-eval unless charging flipped or the level
            // crossed a charging-color band (25-wide).
            if (isCurrentlyCharging == isCharging && pctBand(pct) == pctBand(batteryPct)) {
                batteryPct = pct
                return
            }
            if (isCharging != isCurrentlyCharging) {
                Log.i(TAG, "Battery state changed: charging=$isCurrentlyCharging")
            }

            isCharging = isCurrentlyCharging
            batteryPct = pct
            postUpdateLedState()
        }

        private fun pctBand(pct: Float): Int =
            // Mirrors the charging-color bands in updateLedState exactly
            // (<= boundaries), so a band change always re-evaluates.
            when {
                pct < 0 -> -1
                pct <= 25 -> 0
                pct <= 50 -> 1
                pct <= 75 -> 2
                else -> 3
            }
    }

    private val mediaControllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) {
            Log.i(TAG, "MediaController.Callback: onPlaybackStateChanged state=${state?.state}")
            if (state?.state == PlaybackState.STATE_PLAYING) {
                if (pulseYielded) schedulePulseRestart()
            } else if (pulseOwnsVisualizer()) {
                yieldToPulseForTransition()
            }
            checkMusicState()
        }

        override fun onMetadataChanged(metadata: MediaMetadata?) {
            Log.i(TAG, "MediaController.Callback: onMetadataChanged")
            if (pulseOwnsVisualizer()) yieldToPulseForTransition()
        }
    }

    private val activeSessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { controllers ->
        Log.i(TAG, "MediaSessionManager: OnActiveSessionsChangedListener triggered")
        updateMediaControllers(controllers)
    }

    private fun updateMediaControllers(controllers: List<MediaController>?) {
        // Swap the list under the lock, then touch the binders outside it.
        val old = synchronized(mediaControllersLock) {
            val copy = activeMediaControllers.toList()
            activeMediaControllers.clear()
            copy
        }
        for (controller in old) {
            runCatching { controller.unregisterCallback(mediaControllerCallback) }
        }
        controllers?.forEach { controller ->
            runCatching { controller.registerCallback(mediaControllerCallback) }
        }
        synchronized(mediaControllersLock) {
            if (controllers != null) activeMediaControllers.addAll(controllers)
        }
        checkMusicState()
    }

    private fun checkMusicState() {
        checkMusicState(GameState.focusedPackage(this))
    }

    /**
     * @param foreground pre-resolved focused package, or null to look it
     * up. The periodic poller passes its own lookup so a tick costs one
     * `getTasks` binder call instead of two.
     */
    private fun isMusicPlayingNow(foreground: String?): Boolean {
        val musicApps = sharedPreferences.getStringSet("light_music_apps", emptySet<String>()) ?: emptySet()
        val controllers = synchronized(mediaControllersLock) { activeMediaControllers.toList() }

        var controllerPlaying = false
        try {
            for (controller in controllers) {
                if (controller.playbackState?.state == PlaybackState.STATE_PLAYING) {
                    if (musicApps.contains(controller.packageName)) {
                        controllerPlaying = true
                        if (DEBUG) Log.d(TAG, "checkMusicState: playing from ${controller.packageName}")
                        break
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "checkMusicState: Error checking media controllers", e)
        }

        // Audio fallback: covers empty-controller cases (listener not yet
        // registered) and, crucially, also clears a stuck-true when
        // playback stops — the old shape could only ever set true.
        var fallbackPlaying = false
        if (!controllerPlaying && controllers.isEmpty() && audioManager?.isMusicActive == true) {
            val fg = foreground ?: GameState.focusedPackage(this)
            fallbackPlaying = fg != null && musicApps.contains(fg)
        }
        return controllerPlaying || fallbackPlaying
    }

    private fun checkMusicState(foreground: String?) {
        val musicEnabled = sharedPreferences.getBoolean("light_music_enable", false)
        if (!musicEnabled) {
            musicStopPending = false
            pulseYielded = false
            mainHandler.removeCallbacks(musicStopConfirm)
            ledHandler?.removeCallbacks(pulseRestartRunnable)
            if (isMusicActive) {
                Log.i(TAG, "checkMusicState: Music disabled, but isMusicActive was true")
                isMusicActive = false
                postUpdateLedState()
            }
            return
        }

        if (isMusicPlayingNow(foreground)) {
            musicStopPending = false
            mainHandler.removeCallbacks(musicStopConfirm)
            if (!isMusicActive) {
                Log.i(TAG, "checkMusicState: isMusicActive changed from false to true")
                isMusicActive = true
                postUpdateLedState()
            }
        } else if (isMusicActive && !musicStopPending) {
            // A track skip, seek or lockscreen transport change can briefly
            // report IDLE/BUFFERING. Keep the visualizer alive until the
            // grace period confirms that playback really stopped.
            musicStopPending = true
            mainHandler.postDelayed(musicStopConfirm, MUSIC_STOP_GRACE_MS)
        }
    }

    /**
     * One-shot registrations can fail when a binder isn't published yet
     * (locked boot) or is selinux-blocked. These return whether the
     * callback stuck; the periodic runnable retries until each does.
     * Verbose failure logs live only in the onCreate pass; retries stay
     * silent to avoid a 2s warning loop.
     */
    private fun tryRegisterTelephony(verbose: Boolean = false): Boolean {
        if (telephonyManager == null) telephonyManager = getSystemService(TelephonyManager::class.java)
        return runCatching {
            telephonyManager?.registerTelephonyCallback(mainExecutor, telephonyCallback)
                ?: throw IllegalStateException("telephony service not published yet")
        }.onFailure { e ->
            if (verbose) Log.w(TAG, "Failed to register telephony callback", e)
        }.isSuccess
    }

    private fun tryRegisterCamera(verbose: Boolean = false): Boolean {
        if (cameraManager == null) cameraManager = getSystemService(CameraManager::class.java)
        return runCatching {
            cameraManager?.registerAvailabilityCallback(mainExecutor, cameraCallback)
                ?: throw IllegalStateException("camera service not published yet")
        }.onFailure { e ->
            if (verbose) Log.w(TAG, "Failed to register camera callback", e)
        }.isSuccess
    }

    private fun tryWatchCameraOps(verbose: Boolean = false): Boolean {
        if (appOpsManager == null) appOpsManager = getSystemService(AppOpsManager::class.java)
        return runCatching {
            (appOpsManager ?: throw IllegalStateException("appops not published yet"))
                .startWatchingActive(intArrayOf(AppOpsManager.OP_CAMERA), cameraOpListener)
        }.onFailure { e ->
            if (verbose) Log.w(TAG, "Failed to watch camera appops", e)
        }.isSuccess
    }

    private fun postUpdateLedState() {
        ledHandler?.post { updateLedState() }
    }

    override fun onCreate() {
        super.onCreate()
        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(this)
        // Typed getters return null instead of throwing when a service is
        // not published yet (locked-boot ordering): degrade, never crash,
        // or the whole persistent parts process goes down with us.
        telephonyManager = getSystemService(TelephonyManager::class.java)
        audioManager = getSystemService(AudioManager::class.java)
        cameraManager = getSystemService(CameraManager::class.java)
        keyguardManager = getSystemService(KeyguardManager::class.java)
        keyguardManager?.let { registerKeyguardListener(it) }
        runCatching {
            contentResolver.registerContentObserver(
                Settings.Secure.getUriFor("lockscreen_pulse_enabled"),
                false,
                pulseSettingObserver,
                UserHandle.USER_CURRENT,
            )
        }.onFailure { Log.w(TAG, "Failed to observe Pulse setting", it) }
        mediaSessionManager = getSystemService(MediaSessionManager::class.java)
        wakeLock = createNotificationWakeLock()

        telephonyRegistered = tryRegisterTelephony(verbose = true)
        cameraRegistered = tryRegisterCamera(verbose = true)
        cameraOpWatching = tryWatchCameraOps(verbose = true)

        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        registerReceiver(batteryReceiver, filter, Context.RECEIVER_NOT_EXPORTED)

        sharedPreferences.registerOnSharedPreferenceChangeListener(prefListener)
        visualizerHandlerThread = HandlerThread("VisualizerThread").apply { start() }
        visualizerHandler = Handler(visualizerHandlerThread!!.looper)

        ledHandlerThread = HandlerThread("LedHandlerThread").apply { start() }
        ledHandler = Handler(ledHandlerThread!!.looper)

        isServiceRunning = true
        LedManager.setSuppressed(true)
        val alarms = getSystemService(AlarmManager::class.java)
        quietHours = RgbQuietHours(
            now = { ZonedDateTime.now() },
            schedule = { at, callback ->
                val listener = AlarmManager.OnAlarmListener { callback() }
                quietBoundaryAlarm = listener
                // API 37's listener form needs no PendingIntent/exact-alarm permission.
                // Its lifetime is this existing service; onDestroy cancels it.
                runCatching {
                    checkNotNull(alarms).setExactAndAllowWhileIdle(
                        AlarmManager.RTC_WAKEUP, at, "DashRgbQuietHours",
                        Executor { command -> ledHandler?.post(command) }, listener,
                    )
                }.onFailure { error ->
                    Log.e(TAG, "Quiet-hours alarm unavailable; decorative lights paused", error)
                }.isSuccess
            },
            cancelAlarm = {
                quietBoundaryAlarm?.let { alarms?.cancel(it) }
                quietBoundaryAlarm = null
            },
            onChanged = {
                ledHandler?.post {
                    if (isServiceRunning) {
                        if (!quietHours.isSuppressed()) {
                            refreshGameState()
                            checkMusicState()
                        }
                        updateLedState()
                    }
                }
            },
        )
        // Initialize the policy before onStartCommand can receive the first notification.
        refreshQuietHours()

        try {
            val sessions = mediaSessionManager?.getActiveSessions(null)
            updateMediaControllers(sessions)
            mediaSessionManager?.addOnActiveSessionsChangedListener(activeSessionsListener, null)
            Log.i(TAG, "Registered MediaSessionManager listener")
        } catch (e: SecurityException) {
            Log.w(TAG, "Failed to register MediaSessionManager listener, missing permissions", e)
        } catch (e: Exception) {
            // Locked-boot ordering: the session service binder is not
            // published yet (NPE inside getActiveSessions). Drop the
            // manager so music viz degrades instead of crashing the
            // whole persistent parts process (HTSR included).
            Log.w(TAG, "MediaSessionManager not ready, music effects off", e)
            mediaSessionManager = null
        }

        ledHandler?.postDelayed(backgroundStateRunnable, 2000)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Check receipt as well as dispatch time: a delayed handler must not replay a quiet-time alert.
        val notification = intent?.action == "ACTION_PULSE_NOTIFICATION" && !isDecorativeSuppressed()
        val dynamic = intent?.getBooleanExtra("dynamic", false) ?: false
        ledHandler?.post {
            if (!isServiceRunning) return@post
            if (notification && !isDecorativeSuppressed()) {
                isDynamicNotification = dynamic
                // Preserve existing rhythmic priority; quiet time never queues a pulse.
                notificationDeferred = gameOwnsLed() || musicOwnsLed()
                if (notificationDeferred) {
                    isNotificationPulsing = true
                } else {
                    startPulseWindow()
                }
            }
            updateLedState()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        Log.i(TAG, "onDestroy: stopping service")
        shutdownEffects()
        if (::quietHours.isInitialized) quietHours.stop()
        updateQuietClockReceiver(false)
        ledHandler?.removeCallbacksAndMessages(null)
        runCatching { telephonyManager?.unregisterTelephonyCallback(telephonyCallback) }
        runCatching { cameraManager?.unregisterAvailabilityCallback(cameraCallback) }
        runCatching { appOpsManager?.stopWatchingActive(cameraOpListener) }
        unregisterReceiver(batteryReceiver)
        sharedPreferences.unregisterOnSharedPreferenceChangeListener(prefListener)
        disposePulseObservers()

        try {
            mediaSessionManager?.removeOnActiveSessionsChangedListener(activeSessionsListener)
        } catch (e: Exception) {
            Log.w(TAG, "Error removing MediaSessionManager listener", e)
        }
        updateMediaControllers(emptyList())

        visualizerHandlerThread?.quitSafely()
        ledHandlerThread?.quitSafely()
        synchronized(cameraOpLock) {
            activeCameras.clear()
            cameraOpUsers.clear()
        }
        super.onDestroy()
    }

    /** The same output monitor covers transitions and final teardown, including in-flight frames. */
    private fun shutdownEffects(): Unit = synchronized(effectsLock) {
        if (!isServiceRunning) return
        isServiceRunning = false
        clearNotificationPulse()
        LedManager.setSuppressed(true)
        stopVisualizer()
        LedManager.turnOff()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Game-mode flag re-eval (no foreground lookup of its own) used by
     * the poller, which already resolved the focused package.
     * @return true when the flag changed
     */
    private fun refreshGameState(gameEnabled: Boolean, foreground: String?): Boolean {
        if (gameEnabled) {
            val gameApps = sharedPreferences.getStringSet("light_game_mode_apps", emptySet<String>()) ?: emptySet()
            val currentlyInGame = foreground != null && gameApps.contains(foreground)
            if (currentlyInGame != isGameModeActive) {
                Log.i(TAG, "Game mode active changed from $isGameModeActive to $currentlyInGame")
                isGameModeActive = currentlyInGame
                return true
            }
        } else if (isGameModeActive) {
            Log.i(TAG, "Game mode disabled, disabling game mode state")
            isGameModeActive = false
            return true
        }
        return false
    }

    /** Self-resolving variant: called from pref edits for instant apply. */
    private fun refreshGameState() {
        val gameEnabled = sharedPreferences.getBoolean("light_game_mode_enable", false)
        val foreground =
            if (gameEnabled) GameState.focusedPackage(this) else null
        refreshGameState(gameEnabled, foreground)
    }

    private val backgroundStateRunnable = object : Runnable {
        override fun run() {
            if (!isServiceRunning) return

            var stateChanged = false

            // Late registration retries (see helpers): one-shot onCreate
            // registration can fail on locked boot; retry until each sticks.
            if (!telephonyRegistered) {
                telephonyRegistered = tryRegisterTelephony()
                if (telephonyRegistered) Log.i(TAG, "Telephony callback late-registered")
            }
            if (!cameraRegistered) {
                cameraRegistered = tryRegisterCamera()
                if (cameraRegistered) Log.i(TAG, "Camera callback late-registered")
            }
            if (!cameraOpWatching) {
                cameraOpWatching = tryWatchCameraOps()
                if (cameraOpWatching) Log.i(TAG, "Camera appops late-watching")
            }

            // Effective ringing: cellular TelephonyCallback OR audio-mode
            // RINGTONE, the latter catching VoIP (WhatsApp etc.) which never
            // drives TelephonyManager call state.
            val ringNow = isCellRinging || audioManager?.mode == AudioManager.MODE_RINGTONE
            if (ringNow != isRinging) {
                Log.i(TAG, "Ringing changed from $isRinging to $ringNow")
                isRinging = ringNow
                stateChanged = true
            }

            // Check Game Mode. The focused package is resolved once per
            // tick and shared with the music check below — but only when
            // something actually needs it (game on, or music on with live
            // audio for the fallback).
            val gameEnabled = sharedPreferences.getBoolean("light_game_mode_enable", false)
            val musicEnabled = sharedPreferences.getBoolean("light_music_enable", false)
            val foreground =
                if (gameEnabled || (musicEnabled && audioManager?.isMusicActive == true)) {
                    GameState.focusedPackage(this@LightService)
                } else {
                    null
                }
            if (refreshGameState(gameEnabled, foreground)) stateChanged = true

            // Late retry: if the session binder wasn't published at onCreate
            // (locked-boot ordering) the listener never registered. Re-try
            // here so rhythmic effects recover without a reboot.
            if (mediaSessionManager == null) {
                val mgr = getSystemService(MediaSessionManager::class.java)
                val ok =
                    mgr != null &&
                        runCatching {
                            updateMediaControllers(mgr.getActiveSessions(null))
                            mgr.addOnActiveSessionsChangedListener(activeSessionsListener, null)
                        }.isSuccess
                mediaSessionManager = mgr?.takeIf { ok }
                if (ok) Log.i(TAG, "MediaSessionManager late-registered")
            }

            // Music state (controllers or audio fallback, both directions).
            // Self-posts an LED update on change, so no stateChanged here.
            checkMusicState(foreground)

            if (pulseYielded &&
                (!pulseOwnsVisualizer() || isMusicPlayingNow(null))
            ) {
                // Keyguard gone, Pulse disabled, or the new track is up:
                // reclaim immediately (or retry if Pulse still holds it).
                ledHandler?.removeCallbacks(pulseRestartRunnable)
                ledHandler?.post(pulseRestartRunnable)
            }

            // The global Visualizer can go silent after a track bypass or
            // audio-route change without releasing. Restart it if FFT frames
            // stop while rhythm should still own the strip.
            val rhythmActive =
                (gameOwnsLed() && audioManager?.isMusicActive == true) || musicOwnsLed()
            if (!isDecorativeSuppressed() && !pulseYielded && rhythmActive &&
                (!isVisualizerActive ||
                    android.os.SystemClock.uptimeMillis() - lastFftMs > VIZ_STALE_MS)
            ) {
                Log.w(
                    TAG,
                    "Visualizer ${if (!isVisualizerActive) "inactive" else "stale"}, restarting",
                )
                stopVisualizer()
                startVisualizer()
            }

            if (stateChanged) {
                updateLedState() // since this runnable runs on ledHandler
            }

            ledHandler?.postDelayed(this, 2000)
        }
    }

    @Volatile private var lastBeatColorHex = ""
    // Smooth gradient state: onsets move the target hue, every visualizer
    // tick eases the current hue toward it. Reset per session.
    @Volatile private var beatHue = 0f
    @Volatile private var beatTargetHue = 0f
    private var lastColorMs = 0L

    /** Rolling window used as the beat baseline (DashDazz BeatDetector). */
    private class BeatHistory(private val capacity: Int = 48) {
        private val values = FloatArray(capacity)
        private val times = LongArray(capacity)
        private var index = 0
        private var filled = false

        @Synchronized
        fun push(value: Float, nowMs: Long) {
            values[index] = value
            times[index] = nowMs
            index = (index + 1) % capacity
            if (index == 0) filled = true
        }

        @Synchronized
        fun averageWithin(windowMs: Long, nowMs: Long): Float {
            val total = if (filled) capacity else index
            var sum = 0f
            var count = 0
            for (i in 0 until total) {
                if (nowMs - times[i] <= windowMs) {
                    sum += values[i]
                    count++
                }
            }
            return if (count == 0) 0f else sum / count
        }

        @Synchronized
        fun reset() {
            index = 0
            filled = false
            Arrays.fill(values, 0f)
        }
    }

    private val beatHistory = BeatHistory()
    private val beatTimes = LongArray(8)
    private val beatGapScratch = FloatArray(7)
    private var beatTimeIndex = 0
    private var beatTimesSeen = 0
    @Volatile private var beatThreshold = 1.18f
    private var lastControlMs = 0L
    private var peakNorm = PEAK_FLOOR
    private var fluxPeak = PEAK_FLOOR
    private var prevBass = 0f
    private var lastFrameMs = 0L

    @Volatile private var smoothLevel = 0f
    // Decaying spike on top of smoothLevel so a beat punches without
    // slamming brightness to maximum.
    @Volatile private var beatFlash = 0f
    @Volatile private var lastOnsetMs = 0L

    @Synchronized
    private fun recordBeat(nowMs: Long) {
        beatTimes[beatTimeIndex] = nowMs
        beatTimeIndex = (beatTimeIndex + 1) % beatTimes.size
        beatTimesSeen++
    }

    /** Median interval between recent beats, for tempo-based refractory. */
    @Synchronized
    private fun medianBeatGap(): Float {
        val count = minOf(beatTimesSeen, beatTimes.size)
        if (count < 2) return 0f
        val n = count - 1
        for (i in 1 until count) {
            val cur = beatTimes[(beatTimeIndex - count + i + beatTimes.size * 2) % beatTimes.size]
            val prev = beatTimes[(beatTimeIndex - count + i - 1 + beatTimes.size * 2) % beatTimes.size]
            beatGapScratch[i - 1] = (cur - prev).toFloat()
        }
        Arrays.sort(beatGapScratch, 0, n)
        return beatGapScratch[n / 2]
    }

    @Synchronized
    private fun maybeAdjustSensitivity(nowMs: Long) {
        if (nowMs - lastControlMs < AUTO_CONTROL_MS) return
        lastControlMs = nowMs
        val count = minOf(beatTimesSeen, beatTimes.size)
        var hits = 0
        for (i in 0 until count) {
            if (nowMs - beatTimes[i] <= AUTO_WINDOW_MS) hits++
        }
        val bps = hits / (AUTO_WINDOW_MS / 1000f)
        beatThreshold = when {
            bps < AUTO_TARGET_BPS_MIN ->
                (beatThreshold * (1f - AUTO_STEP)).coerceAtLeast(THRESHOLD_MIN)
            bps > AUTO_TARGET_BPS_MAX ->
                (beatThreshold * (1f + AUTO_STEP)).coerceAtMost(THRESHOLD_MAX)
            else -> beatThreshold
        }
    }

    // Visualizer color source: music pref by default, game pref while a
    // game is focused and audio is playing (game branch sets these).
    @Volatile private var beatUseGameColor = false
    @Volatile private var beatGameColorHex = "gradient"

    // Latest capture state handed to the visualizer thread. One
    // pre-allocated runnable is reused (the old shape allocated a fresh
    // lambda + captures on every FFT callback) and the pending flag
    // coalesces bursts into a single post — the same at-most-one-queued
    // behavior the old removeCallbacksAndMessages gave us.
    @Volatile private var pendingOnset = false
    @Volatile private var pendingBrightness = 0
    @Volatile private var vizPending = false

    /**
     * Bumped on every start/stop of the visualizer. The FFT callback runs
     * on the audio capture thread, so one can be in flight while
     * stopVisualizer() is tearing things down and will happily post a
     * vizUpdate *after* removeCallbacks(). That late update used to call
     * setVisualizerActive() -> cancelSweep(), which killed whichever
     * gradient had just been started (notifications, charging), so the
     * strip went dark when a notification arrived. A queued update is
     * tagged with the generation it was produced under and dropped if the
     * generation moved on.
     */
    @Volatile private var vizGeneration = 0
    @Volatile private var pendingVizGeneration = 0

    /** Consume a latched onset atomically so a concurrent frame cannot steal it. */
    @Synchronized
    private fun consumeOnset(): Boolean {
        val onset = pendingOnset
        pendingOnset = false
        return onset
    }

    private val vizUpdate = Runnable { applyVisualizerFrame() }

    private fun applyVisualizerFrame(): Unit = synchronized(effectsLock) {
        vizPending = false
        if (pendingVizGeneration != vizGeneration || !isVisualizerActive || isDecorativeSuppressed()) return
        val onset = consumeOnset()
        val brightness = pendingBrightness
        LedManager.setVisualizerActive()
        val beatPref = if (beatUseGameColor) beatGameColorHex
        else sharedPreferences.getString("light_music_color", "gradient") ?: "gradient"

        if (beatPref == "gradient") {
            // Beat-locked hue: an onset moves the target by a step, and every
            // tick eases the rendered hue toward it over ~220 ms. The old
            // path picked a random palette colour on each beat, which read as
            // a hard jump.
            val now = System.currentTimeMillis()
            val dt = if (lastColorMs == 0L) 40f
                     else (now - lastColorMs).coerceIn(1L, 200L).toFloat()
            lastColorMs = now
            if (onset) beatTargetHue = (beatTargetHue + BEAT_HUE_STEP) % 360f
            val delta = ((beatTargetHue - beatHue + 540f) % 360f) - 180f
            beatHue = (beatHue + delta * (1f - exp(-dt / BEAT_HUE_TAU_MS)) + 360f) % 360f
            val hex = Integer.toHexString(
                Color.HSVToColor(floatArrayOf(beatHue, 1f, 1f)) and 0xFFFFFF,
            ).padStart(6, '0')
            if (hex != lastBeatColorHex) {
                LedManager.setVisualizerColor(hex)
                lastBeatColorHex = hex
            }
        } else if (beatPref != lastBeatColorHex) {
            LedManager.setVisualizerColor(beatPref)
            lastBeatColorHex = beatPref
        }
        LedManager.setVisualizerBrightness(brightness)
    }

    private fun startVisualizer(): Unit = synchronized(effectsLock) {
        if (isVisualizerActive || isDecorativeSuppressed()) return
        Log.i(TAG, "startVisualizer")
        vizGeneration++
        lastBeatColorHex = ""
        beatHue = 0f
        beatTargetHue = 0f
        lastColorMs = 0L
        beatHistory.reset()
        peakNorm = PEAK_FLOOR
        fluxPeak = PEAK_FLOOR
        prevBass = 0f
        beatThreshold = 1.18f
        beatTimesSeen = 0
        beatTimeIndex = 0
        lastControlMs = 0L
        lastFrameMs = 0L
        smoothLevel = 0f
        beatFlash = 0f
        lastOnsetMs = 0L
        pendingOnset = false
        lastFftMs = android.os.SystemClock.uptimeMillis()
        try {
            val effect = Visualizer(0)
            visualizer = effect
            check(effect.setCaptureSize(Visualizer.getCaptureSizeRange()[1]) == Visualizer.SUCCESS)
            check(effect.setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
                override fun onWaveFormDataCapture(v: Visualizer?, waveform: ByteArray?, samplingRate: Int) {}

                override fun onFftDataCapture(v: Visualizer?, fft: ByteArray?, samplingRate: Int) {
                    lastFftMs = android.os.SystemClock.uptimeMillis()
                    if (fft == null || fft.isEmpty()) return

                    // Kick-band energy. Frequencies come from the real
                    // capture rate, not fixed bin indexes, so the detector
                    // is stable across capture sizes.
                    val bins = fft.size / 2
                    if (samplingRate <= 0) return
                    // Visualizer reports samplingRate in milliHertz.
                    val hzPerBin = (samplingRate / 1000f) / fft.size
                    var bassSum = 0f
                    var wSum = 0f
                    for (i in 0 until bins) {
                        val hz = i * hzPerBin
                        if (hz < KICK_LOW_HZ || hz > KICK_HIGH_HZ) continue
                        val re = fft[i * 2].toFloat()
                        val im = fft[i * 2 + 1].toFloat()
                        // Taper away from the kick centre: the 60-100 Hz
                        // thump must dominate upper-bass harmonics.
                        val w = (1f - abs(hz - KICK_CENTER_HZ) / KICK_HALF_WIDTH_HZ)
                            .coerceAtLeast(0.2f)
                        bassSum += sqrt(re * re + im * im) * w
                        wSum += w
                    }
                    val bass = if (wSum > 0f) bassSum / wSum else 0f

                    val nowMs = android.os.SystemClock.uptimeMillis()
                    val dtMs = if (lastFrameMs == 0L) 40f
                               else (nowMs - lastFrameMs).coerceIn(1L, 200L).toFloat()
                    lastFrameMs = nowMs

                    // Positive flux is the attack of the kick; sustained
                    // bass and vocals produce ~0.
                    val flux = max(0f, bass - prevBass)
                    prevBass = bass

                    // Peak-normalise both so quiet tracks still register.
                    peakNorm =
                        max(peakNorm * exp(-dtMs / PEAK_TAU_MS), max(bass / FFT_MAG_MAX, PEAK_FLOOR))
                    fluxPeak =
                        max(fluxPeak * exp(-dtMs / PEAK_TAU_MS), max(flux / FFT_MAG_MAX, PEAK_FLOOR))
                    val bassNorm = (bass / FFT_MAG_MAX / peakNorm).coerceIn(0f, 1f)
                    val fluxNorm = (flux / FFT_MAG_MAX / fluxPeak).coerceIn(0f, 1f)

                    // Rolling 1s baseline with auto-sensitivity, like DashDazz.
                    val baseline = beatHistory.averageWithin(BEAT_WINDOW_MS, nowMs)
                    beatHistory.push(fluxNorm, nowMs)
                    maybeAdjustSensitivity(nowMs)
                    val gate = max(baseline * beatThreshold, BEAT_GATE_FLOOR)

                    val median = medianBeatGap()
                    val refractory =
                        if (median > 0f) (median * 0.42f).toLong()
                            .coerceIn(MIN_REFRACTORY_MS, MAX_REFRACTORY_MS)
                        else MIN_REFRACTORY_MS
                    val onset = fluxNorm > gate && nowMs - lastOnsetMs >= refractory
                    if (onset) {
                        lastOnsetMs = nowMs
                        recordBeat(nowMs)
                        if (DEBUG) Log.d(TAG, "onset flux=$fluxNorm gate=$gate bass=$bassNorm")
                    }

                    // Level follows both the kick body and its attack. Fast
                    // attack so kicks pop, slow release so it breathes.
                    val level = (bassNorm * 0.7f + fluxNorm * 0.5f).coerceIn(0f, 1f)
                    val target = (level * VISUALIZER_MAX * BRIGHT_GAIN).coerceIn(0f, VISUALIZER_MAX)
                    val tau = if (target > smoothLevel) ATTACK_MS else RELEASE_MS
                    smoothLevel += (target - smoothLevel) * (1f - exp(-dtMs / tau))
                    beatFlash = if (onset) 1f else beatFlash * exp(-dtMs / BEAT_FLASH_DECAY_MS)
                    val brightness =
                        (smoothLevel + beatFlash * VISUALIZER_MAX * BEAT_FLASH)
                            .toInt().coerceIn(0, VISUALIZER_MAX.toInt())

                    // Latch: the handler may not have run yet, and a later
                    // non-onset frame must not erase an onset still pending.
                    if (onset) pendingOnset = true
                    pendingBrightness = brightness
                    val vh = visualizerHandler
                    val gen = vizGeneration
                    if (vh != null && !vizPending && gen == vizGeneration) {
                        pendingVizGeneration = gen
                        vizPending = true
                        vh.post(vizUpdate)
                    }
                }
            }, Visualizer.getMaxCaptureRate() / 2, false, true) == Visualizer.SUCCESS)
            check(effect.setEnabled(true) == Visualizer.SUCCESS)
            isVisualizerActive = true
        } catch (e: Exception) {
            Log.w(TAG, "startVisualizer failed", e)
            isVisualizerActive = false
            runCatching { visualizer?.release() }
            visualizer = null
            // On the lockscreen this usually means Pulse owns the effect.
            // Hand it over instead of fighting it; the restart ladder will
            // reclaim it once Pulse lets go.
            if (pulseOwnsVisualizer()) pulseYielded = true
        }
    }

    private fun stopVisualizer(): Unit = synchronized(effectsLock) {
        // Invalidate first, and do it even when already inactive: an FFT
        // callback racing the teardown can post after removeCallbacks(),
        // and that update must be recognised as stale.
        vizGeneration++
        // Half-open cleanup adapted from oss-dash/android_device_xiaomi_dash 13bc94279fdb.
        if (!isVisualizerActive && visualizer == null) return
        Log.i(TAG, "stopVisualizer")
        // Drop any queued vizUpdate: it would re-power the LEDs through
        // setVisualizerActive right after we turned everything off.
        visualizerHandler?.removeCallbacks(vizUpdate)
        vizPending = false
        runCatching { visualizer?.enabled = false }
        try {
            visualizer?.release()
        } catch (e: Exception) {
            Log.w(TAG, "stopVisualizer failed", e)
        }
        visualizer = null
        isVisualizerActive = false
    }

    private fun stopAllEffects() {
        stopVisualizer()
        LedManager.turnOff()
    }

    /**
     * Shared gradient-vs-solid dispatch: "gradient" runs the hue sweep,
     * anything else calls the solid effect. Keeps the priority branches
     * below from duplicating it.
     */
    private fun applyEffectColor(key: String, default: String, solid: (String) -> Unit) {
        val color = sharedPreferences.getString(key, default) ?: default
        if (color == "gradient") LedManager.setGradientSweep(true)
        else solid(color)
    }

    private fun updateLedState(): Unit = synchronized(effectsLock) {
        // Old queued callbacks must not change a replacement service's shared LED writer.
        if (!isServiceRunning) return
        val suppressed = isDecorativeSuppressed()
        LedManager.setSuppressed(suppressed)
        if (suppressed) {
            clearNotificationPulse()
            stopAllEffects()
            return
        }
        // Re-read current call state when quiet time ends, rather than replaying an old scene.
        isRinging = isCellRinging || audioManager?.mode == AudioManager.MODE_RINGTONE

        LedManager.brightnessScale = sharedPreferences.getInt("light_brightness", 100) / 100f
        LedManager.gradientSpeed = sharedPreferences.getInt("light_gradient_speed", 50)

        // Priority 1: Incoming Call
        if (isRinging) {
            val callEnabled = sharedPreferences.getBoolean("light_incoming_call_enable", false)
            if (callEnabled) {
                Log.d(TAG, "updateLedState: Incoming call priority")
                stopAllEffects()
                applyEffectColor("light_incoming_call_color", "ff0000") { color ->
                    LedManager.setBlink(color, 1000, 1000, 1000, 1000, true)
                }
                return
            }
        }

        // Priority 2: Camera in use
        if (isCameraActive) {
            val cameraEnabled = sharedPreferences.getBoolean("light_camera_enable", false)
            if (cameraEnabled) {
                Log.d(TAG, "updateLedState: Camera priority")
                stopAllEffects()
                applyEffectColor("light_camera_color", "ff0000", LedManager::setStaticColor)
                return
            }
        }

        // Priority 3: Game Mode (beat-reactive while audio plays)
        if (isGameModeActive) {
            val gameEnabled = sharedPreferences.getBoolean("light_game_mode_enable", false)
            if (gameEnabled) {
                val color = sharedPreferences.getString("light_game_mode_color", "gradient") ?: "gradient"
                if (audioManager?.isMusicActive == true) {
                    // Game BGM/SFX: visualizer drives brightness with the
                    // game hue (gradient cycles per beat, like music).
                    Log.d(TAG, "updateLedState: Game beat priority")
                    beatUseGameColor = true
                    beatGameColorHex = color
                    if (!isVisualizerActive) {
                        LedManager.turnOff()
                        startVisualizer()
                    }
                } else {
                    beatUseGameColor = false
                    Log.d(TAG, "updateLedState: Game mode priority")
                    stopAllEffects()
                    applyEffectColor("light_game_mode_color", "gradient", LedManager::setStaticColor)
                }
                return
            }
        }

        // Priority 4: Music Visualizer (active playback wins over ambient charging)
        if (isMusicActive) {
            val musicEnabled = sharedPreferences.getBoolean("light_music_enable", false)
            if (musicEnabled) {
                Log.d(TAG, "updateLedState: Music visualizer priority")
                beatUseGameColor = false
                // Stop gradient/blink if standalone or game was previously active
                if (!isVisualizerActive) {
                    LedManager.turnOff()
                    startVisualizer()
                }
                return
            }
        }

        // Priority 5: Notification Pulse
        //
        // Deliberately below both rhythmic branches. Reaching this point means
        // nothing beat-driven owns the strip, so any notification that was
        // held back is released now and starts its 5s window here.
        if (isNotificationPulsing && notificationDeferred &&
            !gameOwnsLed() && !musicOwnsLed()
        ) {
            Log.i(TAG, "Releasing deferred notification: rhythmic mode idle")
            notificationDeferred = false
            startPulseWindow()
        }
        if (isNotificationPulsing) {
            if (isDynamicNotification) {
                val dynEnabled = sharedPreferences.getBoolean("light_dynamic_notifications_enable", false)
                if (dynEnabled) {
                    Log.d(TAG, "updateLedState: Dynamic notification pulse priority")
                    stopAllEffects()
                    LedManager.setDynamicBlink(1000, 1000, 1000, 1000, true)
                    return
                }
            } else {
                val notifEnabled = sharedPreferences.getBoolean("light_notifications_enable", false)
                if (notifEnabled) {
                    Log.d(TAG, "updateLedState: Notification pulse priority")
                    stopAllEffects()
                    applyEffectColor("light_notifications_color", "ff0000") { color ->
                        LedManager.setBlink(color, 1000, 1000, 1000, 1000, true)
                    }
                    return
                }
            }
        }

        // Priority 6: Charging (pulsing picked color, or battery-level bands)
        if (isCharging) {
            val chargingEnabled = sharedPreferences.getBoolean("light_charging_enable", false)
            if (chargingEnabled) {
                Log.d(TAG, "updateLedState: Charging priority")
                stopAllEffects()
                val mode = sharedPreferences.getString("light_charging_mode", "level") ?: "level"
                val color = if (mode == "custom") {
                    sharedPreferences.getString("light_charging_color", "00ff00") ?: "00ff00"
                } else {
                    // Battery bands: 1-25 red, 26-50 orange, 51-75 yellow, 76-100 green.
                    when {
                        batteryPct < 0 -> "00ff00"
                        batteryPct <= 25 -> "ff0000"
                        batteryPct <= 50 -> "ff7f00"
                        batteryPct <= 75 -> "ffff00"
                        else -> "00ff00"
                    }
                }
                if (color == "gradient") LedManager.setGradientSweep(true)
                else LedManager.setBlink(color, 2000, 1000, 2000, 1000, true)
                return
            }
        }

        // Priority 7: Standalone Color
        val standaloneEnabled = sharedPreferences.getBoolean("light_standalone_enable", false)
        if (standaloneEnabled) {
            Log.d(TAG, "updateLedState: Standalone color priority")
            // Stop visualizer if music mode was previously active
            stopAllEffects()
            applyEffectColor("light_standalone_color", "ff0000", LedManager::setStaticColor)
            return
        }

        // Default: everything off
        stopAllEffects()
    }
}
