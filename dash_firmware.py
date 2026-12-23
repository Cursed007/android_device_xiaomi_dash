# SPDX-License-Identifier: Apache-2.0
"""Validate a stock dump, stage the Global firmware or audit target-files."""
import argparse
import hashlib
import json
import shutil
from pathlib import Path
from tempfile import TemporaryDirectory
from zipfile import ZipFile

DEVICE = Path(__file__).resolve().parent
GLOBAL = 'OS4.0.2.0.XPLMIXM'
INDIA = 'OS4.0.1.0.XPLINXM'


def inventory(version=GLOBAL):
    hashes = json.loads((DEVICE / 'firmware-sha256.json').read_text())[version]
    lines = (DEVICE / 'proprietary-firmware.txt').read_text().splitlines()
    entries = [line for line in lines if line and not line.startswith('#')]
    if sorted(entries) != sorted(name + ';AB' for name in hashes):
        raise ValueError('Firmware list does not match the pinned inventory')
    excluded = {'preloader_raw', 'lk', 'rotfw', 'pvmfw', 'boot', 'init_boot', 'vendor_boot'}
    if len(hashes) != 19 or any(part + '.img' in hashes for part in excluded):
        raise ValueError('Unexpected boot or firmware partition selection')
    return hashes


def check_stream(stream, name, expected):
    digest = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b''):
        digest.update(block)
    if digest.hexdigest() != expected:
        raise ValueError(f'{name}: incorrect firmware SHA-256')


def check_directory(directory, version=GLOBAL, *, stock=False):
    hashes = inventory(version)
    if not stock and (directory.is_symlink() or set(p.name for p in directory.iterdir()) != set(hashes)):
        raise ValueError('Expected only the 19 regional firmware images in radio/')
    for name, expected in hashes.items():
        path = directory / name
        if path.is_symlink() or not path.is_file():
            raise ValueError(f'{name}: expected a regular image')
        with path.open('rb') as stream:
            check_stream(stream, name, expected)


def stage_global(stock, vendor):
    dest = vendor / 'radio'
    if dest.exists() or dest.is_symlink():
        raise ValueError('Use a clean vendor destination without radio/')
    if not (vendor / 'proprietary/vendor/apex/com.google.android.widevine.lazy.apex').is_file():
        raise ValueError('Extract Global OS4 vendor first')
    check_directory(stock, stock=True)
    with TemporaryDirectory(dir=vendor) as tmp:
        radio = Path(tmp) / 'radio'
        radio.mkdir()
        for name in inventory():
            shutil.copyfile(stock / name, radio / name)
        check_directory(radio)
        radio.rename(dest)


def check_target_files(archive):
    hashes = inventory()
    with ZipFile(archive) as z:
        names = z.namelist()
        radio = [p for p in names if p.startswith('RADIO/') and not p.endswith('/')]
        if sorted(radio) != sorted('RADIO/' + p for p in hashes):
            raise ValueError('Missing, duplicate or unexpected target-files radio entries')
        if any(f'IMAGES/{p}.img' in names for p in ('preloader_raw', 'lk', 'rotfw')):
            raise ValueError('Unexpected boot-chain image')
        meta = 'META/ab_partitions.txt'
        if names.count(meta) != 1:
            raise ValueError('Missing or duplicate A/B list')
        ab = z.read(meta).decode().split()
        if len(ab) != len(set(ab)) or set(ab) & {'lk', 'preloader_raw', 'rotfw'}:
            raise ValueError('Duplicate or unqualified A/B partition')
        for name, expected in hashes.items():
            if Path(name).stem not in ab:
                raise ValueError(f'{name}: absent from A/B list')
            for entry in ('RADIO/' + name, 'IMAGES/' + name):
                if names.count(entry) > 1:
                    raise ValueError(f'{name}: multiple copies of {entry}')
                if entry in names:
                    with z.open(entry) as stream:
                        check_stream(stream, entry, expected)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    options = parser.add_mutually_exclusive_group(required=True)
    options.add_argument('--stock', type=Path, help='Global image dump')
    options.add_argument('--india-reference', type=Path, help='Check India without staging')
    options.add_argument('--radio', type=Path, help='Generated Global radio directory')
    options.add_argument('--target-files', type=Path, help='Global target-files ZIP')
    parser.add_argument('--stage', type=Path, help='Global vendor tree, requires --stock')
    args = parser.parse_args()
    if args.stage and not args.stock:
        parser.error('--stage requires the Global --stock dump')
    try:
        if args.stage:
            stage_global(args.stock, args.stage)
            print('Run extract-files.py -m to regenerate the vendor makefiles.')
        elif args.stock:
            check_directory(args.stock, stock=True)
        elif args.india_reference:
            check_directory(args.india_reference, INDIA, stock=True)
        elif args.radio:
            check_directory(args.radio)
        else:
            check_target_files(args.target_files)
    except (ValueError, OSError) as error:
        raise SystemExit(str(error)) from error
    print('Checked 19 images against ' + (INDIA if args.india_reference else GLOBAL))
