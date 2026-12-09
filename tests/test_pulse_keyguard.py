"""Compile the real Pulse ownership methods against a late-service fixture."""
from pathlib import Path
import os,shutil,subprocess,sys,tempfile
root=Path(sys.argv[1]) if len(sys.argv)>1 else Path(__file__).resolve().parents[1]
source=(root/'parts/src/com/xiaomi/settings/light/LightService.kt').read_text()
def method(name):
    start=source.find('    private fun '+name+'(')
    if start<0:return ''
    annotation='    @Synchronized\n' if source[:start].rstrip().endswith('@Synchronized') else ''
    return annotation+source[start:source.index('\n    }',start)+6]
dispose=method('disposePulseObservers')
if not dispose:
    start=source.index('        runCatching { keyguardManager?.removeKeyguardLockedStateListener')
    end=source.index('        keyguardListenerRegistered = false',start)+len('        keyguardListenerRegistered = false')
    dispose='    private fun disposePulseObservers() {\n'+source[start:end]+'\n    }'
compiler=os.environ.get('KOTLINC') or shutil.which('kotlinc')
if not compiler:
    bundled=Path('/Applications/Android Studio.app/Contents/plugins/Kotlin/kotlinc/bin/kotlinc')
    compiler=str(bundled) if bundled.exists() else None
if not compiler:raise SystemExit('Kotlin compiler required')
fixture=r'''
import java.util.concurrent.Executor
class KeyguardManager(var isKeyguardLocked:Boolean) {
 fun interface KeyguardLockedStateListener { fun changed(locked:Boolean) }
 var calls=0
 var reject=false
 fun addKeyguardLockedStateListener(executor:Executor,listener:KeyguardLockedStateListener){
  if(reject)throw IllegalStateException("not ready")
  calls++
 }
 fun removeKeyguardLockedStateListener(listener:KeyguardLockedStateListener){}
}
object UserHandle {const val USER_CURRENT=-2}
object Settings {object Secure {
 var enabled=1
 fun getIntForUser(resolver:Any,key:String,fallback:Int,user:Int)=enabled
}}
class Harness {
 var keyguardManager:KeyguardManager?=null
 var available:KeyguardManager?=null
 var keyguardListenerRegistered=false
 var pulseObserversDisposed=false
 class Resolver {fun unregisterContentObserver(observer:Any){}}
 val contentResolver=Resolver()
 val pulseSettingObserver=Any()
 val mainExecutor=Executor{it.run()}
 val keyguardListener=KeyguardManager.KeyguardLockedStateListener{}
 fun <T> getSystemService(type:Class<T>):T?=type.cast(available)
 METHODS
 fun owns()=pulseOwnsVisualizer()
 fun destroy()=disposePulseObservers()
}
fun main(){
 val h=Harness()
 check(!h.owns()){"service missing should not claim Pulse"}
 val km=KeyguardManager(true);h.available=km
 check(h.owns()){"late KeyguardManager must be resolved when Pulse is enabled"}
 check(h.owns()&&km.calls==1){"listener should register once"}
 km.isKeyguardLocked=false;check(!h.owns()){"unlocked keyguard cannot own Pulse"}
 km.isKeyguardLocked=true;Settings.Secure.enabled=0
 check(!h.owns()){"disabled Pulse cannot own the effect"}
 Settings.Secure.enabled=1
 val retry=Harness();val delayed=KeyguardManager(true);delayed.reject=true;retry.available=delayed
 retry.owns();check(!retry.keyguardListenerRegistered)
 delayed.reject=false;retry.owns();check(retry.keyguardListenerRegistered&&delayed.calls==1)
 val before=km.calls;h.destroy();h.owns()
 check(km.calls==before&&!h.keyguardListenerRegistered){"queued callbacks must not register listeners after destruction"}
 println("PASS: late service lookup, listener retry, lock state and Pulse setting")
}
'''.replace('METHODS',method('pulseOwnsVisualizer')+'\n'+method('registerKeyguardListener')+'\n'+dispose)
with tempfile.TemporaryDirectory() as folder:
    folder=Path(folder);src=folder/'PulseTest.kt';src.write_text(fixture);jar=folder/'test.jar'
    subprocess.run([compiler,str(src),'-include-runtime','-d',str(jar)],check=True)
    subprocess.run(['java','-jar',str(jar)],check=True)
