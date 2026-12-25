# SPDX-License-Identifier: Apache-2.0
"""Run with a normalized OS4.0.2.0.XPLMIXM dump and a fresh vendor/xiaomi/dash."""
import argparse
import hashlib
import sys
from pathlib import Path
from zipfile import ZipFile

DEVICE = Path(__file__).resolve().parents[1]
# SHA-256 of sorted raw input records in sha256sum format, before fixups.
STOCK = '2af119b7df7025d512af74c6412d540fba0708f77648d9ef6114462ce8e95e77'


def sha256(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for buf in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(buf)
    return digest.hexdigest()


def check(dump, vendor):
    files = {}
    for line in (DEVICE / 'proprietary-files.txt').read_text().splitlines():
        if not line or line.startswith('#'):
            continue
        paths = line.split(';')[0].split(':')
        assert paths[0] not in files, line
        files[paths[0]] = paths[-1]
    assert len(files) == len(set(files.values()))
    inventory = ''.join(f'{sha256(dump / p)}  {p}\n' for p in sorted(files))
    assert hashlib.sha256(inventory.encode()).hexdigest() == STOCK, 'Unexpected stock inputs'

    # A missing input can leave extract-utils with exit status zero.
    blobs = vendor / 'proprietary'
    actual = {str(p.relative_to(blobs)) for p in blobs.rglob('*') if p.is_file()}
    expected = set(files.values())
    assert actual == expected, sorted(actual ^ expected)
    make = (vendor / 'Android.bp').read_text() + (vendor / 'dash-vendor.mk').read_text()
    for source_owned in ('odm/etc/init.panel_info.sh',
                         'system_ext/bin/hw/android.hardware.audio.parameter_parser.service',
                         'system_ext/etc/init/android.hardware.audio.parameter_parser.service.rc',
                         'vendor/etc/wifi/p2p_supplicant_overlay.conf',
                         'vendor/etc/wifi/wpa_supplicant_overlay.conf'):
        assert source_owned not in expected, source_owned
        assert 'proprietary/' + source_owned not in make, source_owned
    for dest in expected:
        # All three OS4 partitions store bin/ entries with mode 0755.
        if '/bin/' in dest:
            assert (blobs / dest).stat().st_mode & 0o111 == 0o111, dest
        assert 'proprietary/' + dest in make, dest
    mk = (vendor / 'Android.mk').read_text()
    board = (vendor / 'BoardConfigVendor.mk').read_text()
    radio = vendor / 'radio'
    if radio.exists() or radio.is_symlink():
        sys.path.insert(0, str(DEVICE))
        from dash_firmware import check_directory, inventory

        check_directory(radio)
        assert mk.count('add-radio-file') == len(inventory())
        for name in inventory():
            sha1 = hashlib.sha1((radio / name).read_bytes()).hexdigest()
            assert f'add-radio-file-sha1-checked,radio/{name},{sha1})' in mk
        entries = board.split('AB_OTA_PARTITIONS +=', 1)[1].replace(chr(92), ' ').split()
        assert sorted(entries) == sorted(Path(p).stem for p in inventory())
    else:
        assert 'add-radio-file' not in mk
        assert 'AB_OTA_PARTITIONS' not in board

    euicc = 'mi_ext/product/priv-app/EuiccGoogle_arm64/EuiccGoogle_arm64.apk'
    assert sha256(dump / euicc) == sha256(blobs / files[euicc])
    ims = 'system_ext/priv-app/ImsService/ImsService.apk'
    with ZipFile(dump / ims) as stock, ZipFile(blobs / ims) as patched:
        assert patched.testzip() is None
        assert stock.read('AndroidManifest.xml') == patched.read('AndroidManifest.xml')
        assert stock.read('classes.dex') != patched.read('classes.dex')

    # 0x43f280 is a RequestThread allocation, despite the same size immediate.
    for name, offsets in {
        'libcodec2_fsr': [0x211f8, 0x216a8],
        'libcom.xiaomi.grallocutils': [0x407c, 0x4200, 0x4430],
        'libswtcc': [0x1997c],
        'libmicamera_hal_core': [0x3113c4, 0x313d78],
    }.items():
        data = (blobs / 'vendor/lib64' / (name + '.so')).read_bytes()
        for offset in offsets:
            assert data[offset:offset + 4] == bytes.fromhex('00a68152'), (name, offset)
        if name == 'libmicamera_hal_core':
            assert data[0x43f280:0x43f284] == bytes.fromhex('00208052')
    print(f'Checked {len(files)} OS4 inputs, generated vendor files, IMS, eUICC and graphics')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('dump', type=Path)
    parser.add_argument('vendor', type=Path)
    args = parser.parse_args()
    check(args.dump, args.vendor)
