# SPDX-License-Identifier: Apache-2.0
"""Check the Dash audio host before building, or verify the installed product."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import subprocess
import tempfile

DEVICE = Path(__file__).resolve().parents[1]
ROOT = DEVICE.parents[2]
SRC = DEVICE / 'audio/vendor-extension'
HOST = 'android.hardware.audio.parameter_parser.service'
ADAPTER = 'libaudiohaladaptervendorext.mediatek'
FACTORY = 'createIHalAdapterVendorExtension'
BIN = 'system_ext/bin/hw/' + HOST
LIB = 'system_ext/lib64/' + ADAPTER + '.so'
RC = 'system_ext/etc/init/' + HOST + '.rc'


def check_source():
    # Keep the class, credentials and scheduling of the working Global service.
    rules = [line.strip() for line in (SRC / (HOST + '.rc')).read_text().splitlines()
             if line.strip() and not line.lstrip().startswith('#')]
    assert rules == [
        'service audio_parameter_parser_service /' + BIN, 'class core',
        'user audioserver', 'group media', 'rlimit rtprio 10 10', 'ioprio rt 4',
        'task_profiles ProcessCapacityHigh HighPerformance',
    ], rules
    props = (DEVICE / 'system_ext.prop').read_text().splitlines()
    assert 'ro.audio.ihaladaptervendorextension_enabled=true' in props
    assert 'ro.audio.ihaladaptervendorextension_libname=' + ADAPTER + '.so' in props
    assert (DEVICE / 'device.mk').read_text().count(HOST) == 1
    assert HOST not in (DEVICE / 'extract-files.py').read_text()
    files = (DEVICE / 'proprietary-files.txt').read_text()
    assert HOST not in files
    assert 'vendor/lib64/libaudio_param_parser-vnd.so' in files
    assert 'vendor/bin/hw/android.hardware.audio.service-aidl.mediatek' in files
    vendor = ROOT / 'vendor/xiaomi/dash'
    for f in ('Android.bp', 'dash-vendor.mk'):
        assert HOST not in (vendor / f).read_text(), f
    for f in (BIN, RC):
        assert not (vendor / 'proprietary' / f).exists(), f
    assert (SRC / 'Android.bp').read_text().count('name: "' + HOST + '"') == 1


def check_lifecycle():
    # Compile the actual entry point with test doubles. Returning from the
    # simulated thread pool must also end in failure so init can restart it.
    with tempfile.TemporaryDirectory() as tmp:
        p = Path(tmp)
        (p / 'android').mkdir()
        (p / 'android-base').mkdir()
        (p / 'android-base/logging.h').write_text('#include <iostream>\n#define LOG(x) std::cerr\n')
        (p / 'android/binder_status.h').write_text('constexpr int STATUS_OK = 0;\n')
        (p / 'android/binder_process.h').write_text('void ABinderProcess_joinThreadPool();\n')
        stub = p / 'fake.cpp'
        stub.write_text("""
#include <cstdio>
#include <cstdlib>
extern "C" int createIHalAdapterVendorExtension() {
    std::puts("register");
    return std::atoi(std::getenv("REGISTER_RESULT"));
}
void ABinderProcess_joinThreadPool() { std::puts("join"); }
""")
        binary = p / 'test'
        subprocess.run(['c++', '-std=c++17', '-Wall', '-Wextra', '-Werror', '-I', p,
                        SRC / 'service.cpp', stub, '-o', binary], check=True)
        for code in ('0', '-1', '1'):
            run = subprocess.run([binary], env={'REGISTER_RESULT': code}, capture_output=True,
                                 text=True, timeout=5)
            assert run.returncode == 1, run
            expected = ['register', 'join'] if code == '0' else ['register']
            assert run.stdout.splitlines() == expected, run
            assert ('registered with vendor' in run.stderr) == (code == '0'), run


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def check_product(out):
    host, adapter, rc = (out / f for f in (BIN, LIB, RC))
    assert rc.read_bytes() == (SRC / rc.name).read_bytes()
    modules = ROOT / 'out/soong/.intermediates' / SRC.relative_to(ROOT)
    for name, elf in ((HOST, host), (ADAPTER, adapter)):
        built = list((modules / name).glob('android_arm64*/' + elf.name))
        assert any(digest(f) == digest(elf) for f in built), (name, built)
        assert elf.read_bytes()[:5] == b'\x7fELF\x02', elf
        syms = subprocess.check_output(['readelf', '-W', '--dyn-syms', elf], text=True)
        matches = [line.split() for line in syms.splitlines() if line.endswith(' ' + FACTORY)]
        assert len(matches) == 1 and (matches[0][6] == 'UND') == (elf == host), matches
    dynamic = subprocess.check_output(['readelf', '-Wd', host], text=True)
    needed = re.findall(r'\(NEEDED\).*?\[(.*?)\]', dynamic)
    assert needed.count(ADAPTER + '.so') == 1, needed
    assert 'libbinder_ndk.so' in needed, needed
    assert not any(x.startswith('av-audio-types-') for x in needed), needed
    return {'files': {f: digest(out / f) for f in (BIN, LIB, RC)}}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--product', type=Path)
    parser.add_argument('--evidence', type=Path)
    args = parser.parse_args()
    if not __debug__ or (args.evidence and not args.product):
        parser.error('Run without optimization and give --product when writing evidence')
    check_source()
    if args.product:
        report = check_product(args.product)
        if args.evidence:
            args.evidence.write_text(json.dumps(report, indent=2) + '\n')
        print('Verified source-built parser, adapter, dynamic binding and init file')
    else:
        check_lifecycle()
        print('Verified audio parser ownership, init rules and three startup paths')
