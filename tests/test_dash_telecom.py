# SPDX-License-Identifier: Apache-2.0
"""Check the compile-only signatures against this ROM and optional installed APK."""
from pathlib import Path
import re
import struct
import sys
import zipfile

device = Path(__file__).resolve().parents[1]
root = Path(sys.argv[1])
package = 'com/android/internal/telecom/ITelecomService'
aidl = (root / 'frameworks/base/telecomm/framework/java' / (package + '.aidl')).read_text()
stub = (device / 'parts/telecom-api' / (package + '.java')).read_text()
bp = (device / 'parts/Android.bp').read_text()
assert 'framework-telecom.impl' not in bp
assert 'libs: ["dash-telecom-compile-api"]' in bp
for source in (aidl, stub):
    assert 'package com.android.internal.telecom;' in source
    assert re.search(r'boolean\s+isInManagedCall\(\s*String\s+\w+,\s*String\s+\w+\s*\)', source)
    assert re.search(r'boolean\s+isInEmergencyCall\(\s*\)', source)
assert 'static native ITelecomService asInterface(IBinder binder)' in stub
print('PASS Telecom Binder API matches the Android source')


# A matching Binder interface cannot detect a service hidden from parts_app.
# Check the private rule in the Dash source even when there is no built image.
policy = device / 'sepolicy/private/parts_app.te'
rules = re.sub(r'#.*', '', policy.read_text())
assert re.search(r'(?m)^\s*allow\s+parts_app\s+telecom_service:service_manager\s+find\s*;', rules), (
    'Dash Parts cannot look up Telecom to confirm an ordinary call'
)
print('PASS Dash Parts has the targeted Telecom lookup rule')


def classes(dex):
    # A reference is expected. A definition would shadow the boot class path.
    assert dex.startswith(b'dex\n')
    def u32(pos):
        return struct.unpack_from('<I', dex, pos)[0]
    for i in range(u32(96)):
        type_id = u32(u32(100) + 32 * i)
        string_id = u32(u32(68) + 4 * type_id)
        pos = u32(u32(60) + 4 * string_id)
        while dex[pos] & 0x80:
            pos += 1
        yield dex[pos + 1:dex.index(b'\0', pos + 1)]


if len(sys.argv) == 3:
    with zipfile.ZipFile(sys.argv[2]) as apk:
        dexes = [apk.read(n) for n in apk.namelist() if re.fullmatch(r'classes\d*\.dex', n)]
        assert dexes
        names = {name for dex in dexes for name in classes(dex)}
        prefix = b'L' + package.encode()
        assert not any(name.startswith(prefix) for name in names)
        assert any(prefix + b';' in dex for dex in dexes)
        assert any(b'isInEmergencyCall' in dex for dex in dexes)
    print('PASS APK refers to platform Telecom without packaging replacement classes')
