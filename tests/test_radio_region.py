# SPDX-License-Identifier: Apache-2.0
"""Check the Dash Global radio default in source and optional vendor build.prop files."""
from argparse import ArgumentParser
from pathlib import Path
import re

DEVICE = Path(__file__).resolve().parents[1]
KEY = r'(?:ro|persist)\.vendor\.radio\.build_region'
WRITE = re.compile(rf'\b{KEY}\s*\??=|\bsetprop\s+{KEY}\b')


def check(path, *, vendor=False):
    writes = []
    for line in path.read_text().splitlines():
        code = line.partition('#')[0].strip()
        if WRITE.search(code):
            writes.append(code)
    expected = ['ro.vendor.radio.build_region=global'] if vendor else []
    if writes != expected:
        raise SystemExit(f'{path}: expected {expected}, found {writes}')


if __name__ == '__main__':
    parser = ArgumentParser(description=__doc__)
    parser.add_argument('vendor_props', type=Path, nargs='*')
    args = parser.parse_args()
    # The stock default belongs to the firmware variant, not an ODM SKU.
    check(DEVICE / 'vendor.prop', vendor=True)
    for suffix in ('*.prop', '*.mk', '*.rc', '*.sh'):
        for source in DEVICE.rglob(suffix):
            if source != DEVICE / 'vendor.prop':
                check(source)
    for path in args.vendor_props:
        check(path, vendor=True)
    print('PASS Global radio default, no device or SKU overrides')
