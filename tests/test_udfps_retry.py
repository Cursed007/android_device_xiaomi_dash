"""Exercise the actual handler callbacks with a host-only HAL/touch fixture."""
from pathlib import Path
import os
import re
import subprocess
import tempfile
import sys

root = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parents[1]
source = (root / 'udfps/UdfpsHandler.cpp').read_text()
source = re.sub(r'^#include[^\n]*\n', '', source, flags=re.M)
fixture = r'''
#include <cstdint>
#include <cstdarg>
#include <fcntl.h>
#include <unistd.h>
#include <sys/ioctl.h>
#include <chrono>
#include <fstream>
#include <iostream>
#include <thread>
#include <utility>
#include <vector>
namespace aidl::android::hardware::biometrics::fingerprint { enum class AcquiredInfo { VENDOR=6 }; }
namespace android::base {
class unique_fd {
 int fd_=-1;
 public:
 unique_fd()=default;
 explicit unique_fd(int fd):fd_(fd){}
 ~unique_fd(){if(fd_>=0)close(fd_);}
 unique_fd(unique_fd&& other):fd_(std::exchange(other.fd_,-1)){}
 unique_fd& operator=(unique_fd&& other){if(fd_>=0)close(fd_);fd_=std::exchange(other.fd_,-1);return *this;}
 int get() const{return fd_;}
};
}
struct fingerprint_device_t { int (*extCmd)(fingerprint_device_t*,int,int); };
class UdfpsHandler {
 public:
 virtual ~UdfpsHandler()=default;
 virtual void init(fingerprint_device_t*){}
 virtual void onFingerDown(uint32_t,uint32_t,float,float){}
 virtual void onFingerUp(){}
 virtual void onAcquired(int32_t,int32_t){}
 virtual void onAuthenticationSucceeded(){}
 virtual void onAuthenticationFailed(){}
 virtual void cancel(){}
};
struct UdfpsHandlerFactory { UdfpsHandler* (*create)(); void (*destroy)(UdfpsHandler*); };
int testIoctl(int,unsigned long,...);
#define ioctl testIoctl
#define LOG(level) std::cerr
'''
checks = r'''
std::vector<int> touch;
std::vector<int> pressed;
std::vector<int> nit;
int testIoctl(int,unsigned long request,...) {
 if(request==TOUCH_IOC_COMMON_DATA){
  va_list args;va_start(args,request);auto* data=va_arg(args,touch_base*);va_end(args);
  if(data->mode==THP_FOD_DOWNUP_CTL)touch.push_back(data->data_buf[0]);
 }
 return 0;
}
int extCmd(fingerprint_device_t*,int command,int value){
 if(command==COMMAND_FOD_PRESS_STATUS)pressed.push_back(value);
 if(command==COMMAND_NIT)nit.push_back(value);
 return 0;
}
int main(){
 fingerprint_device_t device{extCmd};
 auto* handler=UDFPS_HANDLER_FACTORY.create();handler->init(&device);
 int failures=0;
 auto expect=[&](bool ok,const char* message){if(!ok){std::cerr<<"FAIL: "<<message<<"\n";++failures;}};
 handler->onFingerDown(0,0,1,1);touch.clear();pressed.clear();
 handler->onAuthenticationFailed();
 expect(touch.empty()&&pressed.empty(),"failed match must preserve finger detection until finger-up");
 handler->onFingerUp();
 expect(!touch.empty()&&touch.back()==0&&!pressed.empty()&&pressed.back()==0,"finger-up releases both interfaces");
 handler->onFingerDown(0,0,1,1);handler->onAuthenticationSucceeded();
 expect(touch.back()==0&&pressed.back()==0,"successful match releases both interfaces");
 touch.clear();pressed.clear();handler->onFingerDown(0,0,1,1);
 expect(touch==std::vector<int>{1}&&pressed==std::vector<int>{1},"new attempt after success must not be swallowed by a cooldown flag");
 handler->onAuthenticationFailed();handler->cancel();
 expect(touch.back()==0&&pressed.back()==0&&nit.back()==0,"cancel after failed match must release touch, press and illumination");
 touch.clear();pressed.clear();nit.clear();handler->onFingerDown(0,0,1,1);
 expect(touch==std::vector<int>{1}&&pressed==std::vector<int>{1}&&nit==std::vector<int>{1},"new session after cancel must accept finger-down");
 if(failures)return 1;
 handler->onFingerUp();handler->cancel();UDFPS_HANDLER_FACTORY.destroy(handler);
 std::cout<<"PASS: failure, finger-up, success, immediate retry and teardown callbacks\n";
}
'''
with tempfile.TemporaryDirectory() as folder:
    path=Path(folder)/'udfps_test.cpp'
    path.write_text(fixture+source+checks)
    binary=Path(folder)/'udfps_test'
    subprocess.run([os.environ.get('CXX','c++'),'-std=c++17',str(path),'-o',str(binary)],check=True)
    subprocess.run([str(binary)],check=True)
