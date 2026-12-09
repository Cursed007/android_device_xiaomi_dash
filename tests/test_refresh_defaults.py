"""Run the actual boot receiver against an in-memory Android settings boundary."""
from pathlib import Path
import os
import shutil
import subprocess
import tempfile
import sys

root=Path(sys.argv[1]) if len(sys.argv)>1 else Path(__file__).resolve().parents[1]
java_home=os.environ.get('JAVA_HOME')
javac=str(Path(java_home)/'bin/javac') if java_home else shutil.which('javac')
java=str(Path(java_home)/'bin/java') if java_home else shutil.which('java')
if not javac or not java:
    raise SystemExit('A JDK is required for the host fixture')
stubs={
'android/content/BroadcastReceiver.java':'package android.content; public abstract class BroadcastReceiver { public abstract void onReceive(Context c,Intent i); }',
'android/content/ContentResolver.java':'package android.content; public class ContentResolver { public final java.util.Map<String,Float> values=new java.util.HashMap<>(); }',
'android/content/Context.java':'package android.content; public class Context { private final ContentResolver r=new ContentResolver(); public ContentResolver getContentResolver(){return r;} }',
'android/content/Intent.java':'package android.content; public class Intent { public static final String ACTION_BOOT_COMPLETED="BOOT"; private final String action; public Intent(String a){action=a;} public String getAction(){return action;} }',
'android/provider/Settings.java':'package android.provider; import android.content.ContentResolver; public class Settings { public static class System { public static float getFloat(ContentResolver r,String k,float d){return r.values.getOrDefault(k,d);} public static boolean putFloat(ContentResolver r,String k,float v){r.values.put(k,v);return true;} } }',
'android/util/Log.java':'package android.util; public class Log { public static int i(String t,String m){return 0;} public static int e(String t,String m,Exception e){return 0;} }',
'org/lineageos/minrefreshrate/RefreshDefaultsTest.java':r'''
package org.lineageos.minrefreshrate;
import android.content.*;
public class RefreshDefaultsTest {
 static void equal(float expected,float actual,String label){if(expected!=actual)throw new AssertionError(label+": expected "+expected+" got "+actual);}
 public static void main(String[] args){
  Context untouched=new Context();new BootReceiver().onReceive(untouched,new Intent("OTHER"));
  if(!untouched.getContentResolver().values.isEmpty())throw new AssertionError("non-boot broadcast changed settings");
  for(float peak:new float[]{0f,-1f,60f,90f,120f}){
   Context c=new Context();c.getContentResolver().values.put("peak_refresh_rate",peak);
   c.getContentResolver().values.put("min_refresh_rate",90f);
   new BootReceiver().onReceive(c,new Intent(Intent.ACTION_BOOT_COMPLETED));
   equal(peak<=0?120:peak,c.getContentResolver().values.getOrDefault("peak_refresh_rate",0f),"peak "+peak);
   equal(90,c.getContentResolver().values.get("min_refresh_rate"),"explicit minimum");
  }
  Context unset=new Context();BootReceiver.applyFloor(unset);
  equal(120,unset.getContentResolver().values.getOrDefault("peak_refresh_rate",0f),"unset peak");
  equal(60,unset.getContentResolver().values.getOrDefault("min_refresh_rate",0f),"unset minimum");
  System.out.println("PASS: boot filtering, missing/invalid peak and persisted user settings");
 }
}
'''
}
with tempfile.TemporaryDirectory() as folder:
    folder=Path(folder)
    for name,content in stubs.items():
        path=folder/name;path.parent.mkdir(parents=True,exist_ok=True);path.write_text(content)
    target=folder/'org/lineageos/minrefreshrate/BootReceiver.java'
    target.write_text((root/'packages/MinRefreshRateCtrl/src/org/lineageos/minrefreshrate/BootReceiver.java').read_text())
    subprocess.run([javac,'-d',str(folder),*[str(p) for p in folder.rglob('*.java')]],check=True)
    subprocess.run([java,'-cp',str(folder),'org.lineageos.minrefreshrate.RefreshDefaultsTest'],check=True)
