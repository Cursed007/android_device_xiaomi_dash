# SPDX-License-Identifier: Apache-2.0
"""Check the Global OS4 MiHwcExtension AIDL instance in source or generated XML."""
from argparse import ArgumentParser
from pathlib import Path
from xml.etree import ElementTree as ET

HAL = 'vendor.xiaomi.hardware.display.mihwcextension'
INSTANCE = 'IMiHwcExtension/default'


def versions(path, role):
    root = ET.parse(path).getroot()
    if root.get('type') != role:
        raise ValueError(f'{path} must be a {role} declaration')
    found = set()
    for hal in root.findall("hal[@format='aidl']"):
        if hal.findtext('name') != HAL:
            continue
        names = {node.text for node in hal.findall('fqname')}
        names.update(iface.findtext('name') + '/' + name.text
                     for iface in hal.findall('interface') for name in iface.findall('instance'))
        if INSTANCE not in names:
            continue
        for version in [v.text for v in hal.findall('version')] or ['1']:
            low, _, high = version.partition('-')
            found.update(range(int(low), int(high or low) + 1))
    return found


def main():
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('manifest', type=Path)
    parser.add_argument('matrices', type=Path, nargs='+')
    args = parser.parse_args()
    offered = versions(args.manifest, 'device')
    accepted = set().union(*(versions(path, 'framework') for path in args.matrices))
    if offered != {2} or not offered <= accepted:
        raise SystemExit(f'{HAL}.{INSTANCE} requires OS4 V2, device {sorted(offered)}, framework {sorted(accepted)}')
    print(f'PASS {HAL}.{INSTANCE} V2 covered by framework {sorted(accepted)}')


if __name__ == '__main__':
    main()
