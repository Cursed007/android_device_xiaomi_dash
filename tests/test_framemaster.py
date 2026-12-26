# SPDX-License-Identifier: Apache-2.0
"""Check Global OS4 FrameMaster declaration, ownership and registration policy."""
import argparse
from pathlib import Path
import subprocess
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
HAL = 'vendor.xiaomi.hardware.framemaster'
INSTANCE = 'IFrameMaster/default'
LABEL = 'vendor_hal_framemaster_service'
SERVER = 'vendor_hal_displayfeature_default'


def check_declarations(manifest, matrix, contexts):
    for path, role in ((manifest, 'device'), (matrix, 'framework')):
        root = ET.parse(path).getroot()
        assert root.get('type') == role, path
        entries = [h for h in root.findall('hal') if h.findtext('name') == HAL]
        assert len(entries) == 1, f'{path}: expected one {HAL} entry'
        hal = entries[0]
        assert hal.get('format') == 'aidl', path
        # Stock omits the version element, which means AIDL V1.
        assert [v.text for v in hal.findall('version')] in ([], ['1']), path
        instances = [n.text for n in hal.findall('fqname')]
        instances.extend(i.findtext('name') + '/' + n.text
                         for i in hal.findall('interface') for n in i.findall('instance'))
        assert instances == [INSTANCE], (path, instances)
    service = f'{HAL}.{INSTANCE}'
    context = f'u:object_r:{LABEL}:s0'
    rows = [line.partition('#')[0].split() for line in contexts.read_text().splitlines()]
    assert [r for r in rows if service in r or context in r] == [[service, context]], contexts


def test_source():
    policy = ROOT / 'sepolicy/vendor'
    check_declarations(ROOT / 'manifest.xml', ROOT / 'compatibility_matrix.device.xml',
                       policy / 'service_contexts')
    blobs = (ROOT / 'proprietary-files.txt').read_text().splitlines()
    for name in ('libframemaster.so', 'libframemasterintf.so', HAL + '-V1-ndk.so'):
        assert 'odm/lib64/' + name in blobs, name
    assert not any('framemaster' in b and '/vintf/' in b for b in blobs), 'duplicate fragment'
    assert f'type {LABEL}, protected_service, service_manager_type, hal_service_type;' in (
        policy / 'service.te').read_text().splitlines()
    assert f'hal_attribute_service(vendor_hal_displayfeature, {LABEL})' in (
        policy / 'vendor_hal_displayfeature.te').read_text().splitlines()
    assert f'hal_server_domain({SERVER}, vendor_hal_displayfeature)' in (
        policy / (SERVER + '.te')).read_text().splitlines()


def check_product(product, analyzer):
    check_declarations(product / 'vendor/etc/vintf/manifest.xml',
                       product / 'system/etc/vintf/compatibility_matrix.device.xml',
                       product / 'vendor/etc/selinux/vendor_service_contexts')
    policy = product / 'odm/etc/selinux/precompiled_sepolicy'
    # The analyzer must find a grant to DisplayFeature and reject every other publisher.
    for subject, granted in ((SERVER, True), ('{ domain -' + SERVER + ' }', False)):
        rule = f'neverallow {subject} {LABEL}:service_manager add;'
        result = subprocess.run([analyzer, policy, 'neverallow', '-w', '-n', rule],
                                capture_output=True, text=True)
        output = (result.stderr + result.stdout).strip()
        if granted:
            assert result.returncode != 0 and 'neverallow violated by allow' in output, (rule, output)
        else:
            assert result.returncode == 0 and not output, (rule, output)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--compiled', nargs=2, type=Path, metavar=('PRODUCT', 'ANALYZER'))
    args = parser.parse_args()
    test_source()
    if args.compiled:
        check_product(*args.compiled)
    print('PASS FrameMaster V1 registration checks' + (' including compiled policy' if args.compiled else ' (source)'))
