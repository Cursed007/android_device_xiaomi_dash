# SPDX-License-Identifier: Apache-2.0
"""Verify that only the optional Xiaomi name is discoverable from touch."""
import argparse
from pathlib import Path
import subprocess
import xml.etree.ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
EXT = 'vendor.xiaomi.hardware.fingerprintextension.IXiaomiFingerprint/default'
LABEL = 'vendor_hal_fingerprint_service_xiaomi'
TOUCH = 'hal_touchfeature_xiaomi_default'


def test_declarations(manifest=ROOT/'manifest.xml', contexts=ROOT/'sepolicy/vendor/service_contexts'):
    services = {}
    for line in Path(contexts).read_text().splitlines():
        fields = line.partition('#')[0].split()
        if fields:
            services.setdefault(fields[1].split(':')[2], []).append(fields[0])
    assert services.get(LABEL) == [EXT], 'Xiaomi lookup needs a unique service type'
    assert EXT not in services.get('hal_fingerprint_service', []), 'broad label'
    offered = {f"{hal.findtext('name')}.{name.text}" for hal in ET.parse(manifest).findall('hal')
               for name in hal.findall('fqname')}
    assert EXT not in offered, 'stock-only extension advertised without a provider'
    for instance in ['vendor.qti.hardware.fingerprint.IQfpExtendedFingerprint/default',
                     'vendor.xiaomi.hardware.fx.tunnel.IMiFxTunnel/default']:
        assert instance in offered and instance in services['hal_fingerprint_service'], instance


def check_policy(analyzer, policy):
    # Android's analyzer reports a neverallow violation iff the permission is granted.
    def allowed(rule):
        p = subprocess.run([analyzer, policy, 'neverallow', '-w', '-n', 'neverallow '+rule+';'],
                           capture_output=True, text=True)
        text = (p.stderr+p.stdout).strip()
        if p.returncode == 0 and not text:
            return False
        if p.returncode != 0 and 'neverallow violated by allow' in text:
            return True
        raise RuntimeError(f'Cannot query {rule}: {text}')
    assert allowed(f'{TOUCH} {LABEL}:service_manager find'), 'missing narrow lookup'
    assert allowed(f'hal_fingerprint_default {LABEL}:service_manager add')
    for rule in (f'{TOUCH} hal_fingerprint_service:service_manager find',
                 f'{TOUCH} {LABEL}:service_manager add',
                 f'{TOUCH} hal_fingerprint_default:binder call',
                 'shell hal_audio_default:binder call'):
        assert not allowed(rule), rule


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--compiled', nargs=4, metavar=('MANIFEST', 'CONTEXTS', 'ANALYZER', 'POLICY'))
    args = parser.parse_args()
    if args.compiled:
        manifest, contexts, analyzer, policy = args.compiled
        check_policy(analyzer, policy)
        test_declarations(manifest, contexts)
    else:
        test_declarations()
    print('PASS Xiaomi fingerprint extension lookup isolation')
