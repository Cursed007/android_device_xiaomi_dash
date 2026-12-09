"""Exercise the real Visualizer setup/catch path with native status failures."""
from pathlib import Path
import os, shutil, subprocess, sys, tempfile

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[1]
source = (root / 'parts/src/com/xiaomi/settings/light/LightService.kt').read_text()
start = source.index('        try {', source.index('    private fun startVisualizer('))
end = source.index('\n    }', start)
setup = source[start:end]
listener_start = setup.index('object : Visualizer.OnDataCaptureListener {')
listener_end = setup.index('}, Visualizer.getMaxCaptureRate()', listener_start)
setup = setup[:listener_start] + 'object : Visualizer.OnDataCaptureListener {}' + setup[listener_end + 1:]
compiler = os.environ.get('KOTLINC') or shutil.which('kotlinc')
if not compiler:
    compiler = '/Applications/Android Studio.app/Contents/plugins/Kotlin/kotlinc/bin/kotlinc'
java_home = Path(os.environ['JAVA_HOME']) if os.environ.get('JAVA_HOME') else None
javac = str(java_home / 'bin/javac') if java_home else shutil.which('javac')
java = str(java_home / 'bin/java') if java_home else shutil.which('java')
native = r'''
public class Visualizer {
 public static final int SUCCESS=0;
 public interface OnDataCaptureListener {}
 public static String fail="";
 public static Visualizer latest;
 public int releases=0;
 private boolean enabled;
 private int captureSize;
 public Visualizer(int session){latest=this;}
 public static int[] getCaptureSizeRange(){return new int[]{128,1024};}
 public static int getMaxCaptureRate(){return 20000;}
 public int getCaptureSize(){return captureSize;}
 public int setCaptureSize(int size){captureSize=size;return fail.equals("size")?-5:SUCCESS;}
 public int setDataCaptureListener(OnDataCaptureListener listener,int rate,boolean wave,boolean fft){return fail.equals("listener")?-5:SUCCESS;}
 public boolean getEnabled(){return enabled;}
 public int setEnabled(boolean value){enabled=value;return fail.equals("enable")?-5:SUCCESS;}
 public void release(){releases++;}
}
'''
harness = r'''
object Log {fun w(tag:String,message:String,error:Exception){}}
class Harness {
 var visualizer:Visualizer?=null
 var isVisualizerActive=false
 var pulseYielded=false
 val TAG="test"
 fun pulseOwnsVisualizer()=false
 fun start(){
 SETUP
 }
}
fun main(){
 for(failure in listOf("", "size", "listener", "enable")){
  Visualizer.fail=failure
  val h=Harness();h.start()
  if(failure.isEmpty()){
   check(h.isVisualizerActive&&h.visualizer!=null&&Visualizer.latest.releases==0){"successful setup must remain active"}
  }else{
   check(!h.isVisualizerActive&&h.visualizer==null&&Visualizer.latest.releases==1){"$failure status failure must release the effect and remain inactive"}
  }
 }
 println("PASS: setup success and capture-size/listener/enable status failures")
}
'''.replace('SETUP', setup)
with tempfile.TemporaryDirectory() as folder:
    folder = Path(folder)
    (folder / 'Visualizer.java').write_text(native)
    (folder / 'SetupTest.kt').write_text(harness)
    subprocess.run([javac, '-d', str(folder), str(folder / 'Visualizer.java')], check=True)
    jar = folder / 'test.jar'
    subprocess.run([compiler, str(folder / 'SetupTest.kt'), '-classpath', str(folder), '-include-runtime', '-d', str(jar)], check=True)
    subprocess.run([java, '-cp', os.pathsep.join([str(jar), str(folder)]), 'SetupTestKt'], check=True)
