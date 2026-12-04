"""Compile the actual pinned getNewOutputDevices recent-strategy branch against a minimal route fixture."""
from pathlib import Path
import os
import subprocess
import tempfile
import sys
source = Path(sys.argv[1]).read_text()
start = source.index("        const auto strat = outputDesc->getMostRecentStrategy", source.index("DeviceVector AudioPolicyManager::getNewOutputDevices("))
end = source.index('    ALOGV("%s io %d selected devices', start)
branch = source[start:end].rstrip().removesuffix("}").rstrip()
program = r"""
#include <algorithm>
#include <cstdio>
#include <memory>
#include <vector>
using namespace std;
enum { PRODUCT_STRATEGY_NONE=-1, VOICE=1, MUSIC, AUDIO_STREAM_MUSIC=MUSIC,
       AUDIO_OUTPUT_FLAG_VOIP_RX=0x8000, AUDIO_MODE_NORMAL=0, AUDIO_MODE_IN_COMMUNICATION=3,
       AUDIO_DEVICE_OUT_EARPIECE=1, AUDIO_DEVICE_OUT_SPEAKER=2, AUDIO_DEVICE_OUT_BLE_HEADSET=99 };
#define ALOGI(...)
struct DeviceVector : vector<int> {
    using vector::vector;
    bool onlyContainsDevicesWithType(int d) const {return !empty() && all_of(begin(),end(),[d](int x){return x==d;});}
    bool contains(int d) const {return find(begin(),end(),d)!=end();}
    int itemAt(size_t n) const{return at(n);}
};
struct Out {
    int mFlags, recent, active, module, route;
    bool supports;
    int getMostRecentStrategy(int) const{return recent;}
    bool isStrategyActive(int s) const{return active==s;}
    bool isActive() const{return active!=0;}
    bool sharesHwModuleWith(Out* d) const{return module==d->module;}
    DeviceVector filterRoutableDevices(const DeviceVector& d) const{return supports?d:DeviceVector{};}
};
struct Outputs : vector<Out*> {using vector::vector; Out* valueAt(size_t i) const{return at(i);}};
struct Engine {
    int mode, fallback;
    int getPhoneState() const{return mode;}
    DeviceVector getOutputDevicesForStrategy(int,void*,bool) const{return {fallback};}
};
struct Policy {
    Engine* mEngine; Outputs mOutputs; DeviceVector mAvailableOutputDevices;
    int mCommunnicationStrategy=VOICE;
    int streamToStrategy(int s,int) const{return s;}
    DeviceVector getNewOutputDevices(Out* outputDesc,bool fromCache){
        if(outputDesc->isActive())return {outputDesc->route};
        DeviceVector devices;
        BRANCH
        return devices;
    }
};
int main(){
    int failures=0;
    auto check=[&](const char* label,int expected,int mode,int fallback,int flags,int music,int module,bool avail,bool supports,int recent){
        Engine e{mode,fallback}; Out voip{flags,recent,0,1,1,supports}, media{8,0,music?MUSIC:0,module,music,true};
        Policy p{&e,{&voip,&media},avail?DeviceVector{99,1,2}:DeviceVector{1,2}};
        auto actual=p.getNewOutputDevices(&voip,false);
        if(actual.size()!=1 || actual.front()!=expected){fprintf(stderr,"%s: expected %d got %d\n",label,expected,actual.empty()?-1:actual.front());++failures;}
    };
    check("VoIP teardown while LE music plays",99,0,1,0x8000,99,1,true,true,VOICE);
    check("actual communication session",1,3,1,0x8000,99,1,true,true,VOICE);
    check("Buds disconnected",1,0,1,0x8000,99,1,false,true,VOICE);
    check("media paused",1,0,1,0x8000,0,1,true,true,VOICE);
    check("explicit media speaker",1,0,1,0x8000,2,1,true,true,VOICE);
    check("different hardware module",1,0,1,0x8000,99,2,true,true,VOICE);
    check("unsupported output",1,0,1,0x8000,99,1,true,false,VOICE);
    check("explicit fallback speaker",2,0,2,0x8000,99,1,true,true,VOICE);
    check("unrelated output",1,0,1,8,99,1,true,true,VOICE);
    check("unrelated old strategy",1,0,1,0x8000,99,1,true,true,MUSIC);
    return failures!=0;
}
""".replace("BRANCH",branch)
with tempfile.TemporaryDirectory() as td:
    p=Path(td)/'test.cpp'
    p.write_text(program)
    out=Path(td)/'test'
    subprocess.run([os.environ.get('CXX','c++'),'-std=c++17',str(p),'-o',str(out)],check=True)
    subprocess.run([str(out)],check=True)
