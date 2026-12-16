#include "ChargingSpeed.h"
#include "ChargingLimit.h"
#include <map>
#include <cassert>
#include <iostream>
#include <vector>
using namespace dash::health;
using namespace std;
struct Nodes:NodeIO {
    map<string,string> data{{"online","1"},{"mode","0"},{"grade","-1"},{"raw","-1"},{"min","75"},{"max","80"}};
    vector<pair<string,string>> writes;
    string fail;
    bool echo=true;
    bool read(const string& k,string* out,string* err) override {
        if(!data.count(k)){*err="missing";return false;} *out=data[k];return true;
    }
    bool write(const string& k,const string& v,string* err) override {
        writes.emplace_back(k,v);
        if(k==fail){*err="I/O";return false;}
        if (echo && k=="grade") {
            if(v=="0:manual") data["mode"]="0";
            else {
                assert(v=="0:smart" || v=="2:smart" || v=="4:smart" || v=="8:smart");
                data["mode"]=to_string(16+v[0]-'0');
            }
            data["grade"]=v.substr(0,1);
        } else if(echo) data[k]=v;
        return true;
    }
};
int main(){
    Nodes n; string err; SpeedFailure fail;
    ChargingSpeedController s(n,{"grade","mode","raw","online"});
    assert(s.setMode(2,&err) && n.data["grade"]=="0" && n.writes.size()==1);
    assert(s.reconcile(&err) && n.writes.size()==1);
    n.writes.clear();
    assert(s.setMode(4,&err) && n.data["mode"]=="24" && s.state().appliedSic==8 && s.state().appliedOrigin==16);
    assert(s.reconcile(&err) && n.writes.size()==1);
    for(int grade:{0,2,4,8,-1}){
        n.data["raw"]=to_string(grade);
        assert(s.reconcile(&err));
        assert(s.state().appliedSic==(grade==-1?8:grade));
        assert(s.state().appliedOrigin==16 && s.state().selectedMode==4);
        assert(n.data["grade"]==to_string(grade==-1?8:grade));
    }
    cout<<"PASS Balanced, Top speed, all smart grades and fallback, origin bit, no duplicate writes"<<endl;
    n.data["grade"]="-1";
    assert(s.reconcile(&err) && n.data["grade"]=="8" && n.data["mode"]=="24");
    n.data["grade"]="invalid";
    assert(!s.reconcile(&err));
    n.data["grade"]="8";
    n.data["raw"]="3"; auto count=n.writes.size();
    assert(!s.reconcile(&err) && n.writes.size()==count);
    assert(!s.setMode(3,&err,&fail) && fail==SpeedFailure::InvalidArgument);
    n.data["online"]="0";
    assert(s.setMode(2,&err)&&!s.state().online && n.writes.size()==count);
    n.data["online"]="1";assert(s.reconcile(&err)&&n.data["mode"]=="0");
    assert(s.state().selectedMode==2 && s.state().appliedOrigin==0);
    cout<<"PASS invalid grade and mode, unplugged selection and reconnect"<<endl;
    n.data["raw"]="-1"; n.echo=false;
    assert(!s.setMode(4,&err,&fail) && fail==SpeedFailure::Io && s.state().selectedMode==2);
    n.echo=true;assert(s.setMode(4,&err));
    n.data["mode"]="0"; n.fail="grade";assert(!s.reconcile(&err));
    count=n.writes.size();assert(!s.reconcile(&err) && n.writes.size()==count);
    n.fail="";assert(s.setMode(4,&err) && s.state().appliedSic==8);
    cout<<"PASS readback mismatch, write failure, feedback-loop guard, explicit retry"<<endl;
    PowerEvent e;
    const char ok[]="change@power\0POWER_SUPPLY_NAME=usb\0POWER_SUPPLY_SMART_SIC_MODE=4";
    const char dup[]="POWER_SUPPLY_NAME=usb\0POWER_SUPPLY_NAME=usb";
    assert(parsePowerEvent(ok,sizeof(ok),&e) && e.usbChanged && e.smartSic);
    assert(!parsePowerEvent(ok,sizeof(ok)-1,&e));assert(!parsePowerEvent(dup,sizeof(dup),&e));
    cout<<"PASS complete, truncated and duplicate power events"<<endl;
    ChargingLimitController c(n,"min","max"); ChargingLimit l{};
    assert(c.get(&l,&err) && l.min==75 && l.max==80);
    count=n.writes.size();assert(c.set({75,80},&err)&&n.writes.size()==count);
    assert(!c.set({78,80},&err)&&n.writes.size()==count);
    assert(c.set({0,100},&err)&&c.set({75,80},&err));
    assert(c.get(&l,&err)&&l.min==75 && l.max==80);
    n.echo=false;assert(!c.set({80,85},&err));
    cout<<"PASS simulated 80% ceiling with 5-point hysteresis, invalid pair, release, restore and verify failure"<<endl;
}
