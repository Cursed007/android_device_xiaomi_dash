# SPDX-License-Identifier: Apache-2.0
"""Run the Dash touch rate service against host Android stand-ins, with no device."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import unittest

SERVICE = (Path(__file__).resolve().parents[1] /
           "parts/src/com/xiaomi/settings/touch/TouchReportRateService.kt")

FIXTURE = r'''
@file:Suppress("UNUSED_PARAMETER")

class Display(val state: Int) {
    companion object {
        const val DEFAULT_DISPLAY = 0
        const val STATE_ON = 2
    }
}
class DisplayManager(val panel: Display?) {
    fun getDisplay(id: Int): Display? = if (id == Display.DEFAULT_DISPLAY) panel else null
}
open class Context {
    val contentResolver = Resolver()
    var displays: DisplayManager? = null
    var denied = false
    val lookups = mutableListOf<Class<*>>()
    fun <T> getSystemService(type: Class<T>): T? {
        lookups.add(type)
        if (denied || type != DisplayManager::class.java) throw SecurityException()
        return type.cast(displays)
    }
    fun startServiceAsUser(intent: Intent, user: Int) {}
    companion object { const val RECEIVER_NOT_EXPORTED = 4 }
}
open class Service : Context() {
    val receivers = mutableMapOf<String, BroadcastReceiver>()
    fun registerReceiver(r: BroadcastReceiver, f: IntentFilter, flags: Int) {
        f.actions.forEach { receivers[it] = r }
    }
    fun unregisterReceiver(r: BroadcastReceiver) { receivers.values.removeAll { it == r } }
    fun send(action: String) = receivers.getValue(action).onReceive(this, Intent(action))
    open fun onCreate() {}
    open fun onDestroy() {}
    open fun onBind(intent: Intent?): IBinder? = null
    open fun onStartCommand(intent: Intent?, flags: Int, startId: Int) = 0
    companion object { const val START_STICKY = 1 }
}
class Intent(val action: String) {
    constructor(context: Context, type: Class<*>) : this("")
    companion object {
        const val ACTION_SCREEN_ON = "on"
        const val ACTION_SCREEN_OFF = "off"
        const val ACTION_PACKAGE_CHANGED = "package"
    }
}
class IntentFilter(action: String) {
    val actions = mutableListOf(action)
    fun addAction(action: String) { actions.add(action) }
    fun addDataScheme(scheme: String) {}
}
abstract class BroadcastReceiver { abstract fun onReceive(context: Context, intent: Intent) }
abstract class ContentObserver(handler: Handler) { abstract fun onChange(selfChange: Boolean) }
class Resolver {
    val observers = mutableMapOf<String, ContentObserver>()
    fun registerContentObserver(key: String, descend: Boolean, observer: ContentObserver, user: Int) {
        observers[key] = observer
    }
    fun unregisterContentObserver(observer: ContentObserver) { observers.values.remove(observer) }
}
object Looper { fun getMainLooper() = Unit }
class Handler(looper: Unit) {
    companion object { var delayed: (() -> Unit)? = null }
    fun postDelayed(block: () -> Unit, delay: Long) { delayed = block }
    fun removeCallbacksAndMessages(token: Any?) { delayed = null }
}
interface IBinder
object Log {
    const val DEBUG = 3
    fun isLoggable(tag: String, level: Int) = false
    fun d(tag: String, message: String) {}
}
object UserHandle { const val USER_CURRENT = -2; const val CURRENT = -2 }
object Settings { object System {
    var saved = 1
    fun getUriFor(key: String) = key
    fun getIntForUser(r: Resolver, key: String, fallback: Int, user: Int) = saved
    fun putIntForUser(r: Resolver, key: String, v: Int, user: Int): Boolean { saved = v; return true }
} }
object GameState {
    const val GAMESPACE_LIST_KEY = "games"
    var playing = false
    var duringLookup: (() -> Unit)? = null
    fun isGameActive(context: Context): Boolean {
        duringLookup?.invoke()
        return playing
    }
}
val events = mutableListOf<String>()
object FileUtils {
    fun isFileWritable(path: String) = true
    fun writeLine(path: String, value: String) { events.add(value) }
}
object TouchFeatureCompat { fun setGameMode(value: Boolean) { events.add("game=$value") } }
object HtsrSwitchProvider { fun notifyChanged(context: Context) { events.add("switch") } }
object TouchReportRateTileService { fun requestUpdate(context: Context) { events.add("tile") } }

fun expect(vararg wanted: String) {
    check(events == wanted.toList()) { "Expected "+wanted.toList()+", saw "+events }
    events.clear()
}

fun main() {
    // Off, doze, suspended, unknown, missing display, missing manager and lookup failure.
    for (state in listOf(1, 3, 4, 6, 0, -1, -2, -3)) {
        val service = TouchReportRateService()
        if (state >= -1) service.displays = DisplayManager(if (state == -1) null else Display(state))
        service.denied = state == -3
        service.onCreate()
        expect("120", "game=false")
        check(service.lookups == listOf(DisplayManager::class.java))
        check(Settings.System.saved == 1)
        service.contentResolver.observers.getValue(TouchReportRateService.SETTING_KEY).onChange(false)
        expect()
        service.send("on")
        expect("240", "game=true")
        check(Handler.delayed != null)
        service.send("off")
        expect("120", "game=false")
        check(Handler.delayed == null)
        service.onDestroy()
    }
    val service = TouchReportRateService()
    service.displays = DisplayManager(Display(Display.STATE_ON))
    service.onCreate()
    expect("240", "game=true")
    service.send("on")
    expect("240", "game=true")
    val restore = checkNotNull(Handler.delayed)
    restore()
    expect("240", "game=true")
    // SCREEN_OFF wins even if the display manager still reports ON during the transition.
    service.send("off")
    expect("120", "game=false")
    check(Handler.delayed == null)
    restore()
    check(TouchReportRateService.setForced(service, false))
    expect("switch", "tile")
    service.contentResolver.observers.getValue(GameState.GAMESPACE_LIST_KEY).onChange(false)
    service.send("package")
    expect()
    check(TouchReportRateService.setForced(service, true))
    expect("switch", "tile")
    service.contentResolver.observers.getValue(TouchReportRateService.SETTING_KEY).onChange(false)
    expect()
    service.send("on")
    expect("240", "game=true")
    GameState.playing = true
    check(TouchReportRateService.setForced(service, false))
    expect("120", "switch", "tile")
    service.contentResolver.observers.getValue(TouchReportRateService.SETTING_KEY).onChange(false)
    expect("120")
    service.send("package")
    expect()
    GameState.playing = false
    service.contentResolver.observers.getValue(GameState.GAMESPACE_LIST_KEY).onChange(false)
    expect("120", "game=false")
    service.onDestroy()
    check(service.receivers.isEmpty() && service.contentResolver.observers.isEmpty())
    check(Handler.delayed == null)

    // A direct caller can arrive before the service restarts.
    service.denied = true
    check(TouchReportRateService.setForced(service, true))
    expect("switch", "tile")
    service.denied = false
    service.onCreate()
    expect("240", "game=true")
    // A binder caller can already be resolving the focused app when SCREEN_OFF lands.
    GameState.duringLookup = { service.send("off") }
    check(TouchReportRateService.setForced(service, true))
    expect("120", "game=false", "switch", "tile")
    service.onDestroy()
}
'''


class TouchReportRate(unittest.TestCase):
    def test_primary_display_and_callbacks(self):
        compiler = os.environ.get("KOTLINC") or shutil.which("kotlinc")
        if not compiler:
            compiler = "/Applications/Android Studio.app/Contents/plugins/Kotlin/kotlinc/bin/kotlinc"
        if not Path(compiler).is_file() or not shutil.which("java"):
            self.skipTest("Install Kotlin and Java to run the touch service fixture")
        source = SERVICE.read_text()
        self.assertIn("import android.hardware.display.DisplayManager", source)
        self.assertIn("import android.view.Display", source)
        with tempfile.TemporaryDirectory() as tmp:
            src, jar = Path(tmp) / "ServiceTest.kt", Path(tmp) / "test.jar"
            src.write_text(FIXTURE + source[source.index("class TouchReportRateService"):])
            subprocess.run([compiler, str(src), "-include-runtime", "-d", str(jar)], check=True)
            subprocess.run(["java", "-jar", str(jar)], check=True)


if __name__ == "__main__":
    unittest.main()
