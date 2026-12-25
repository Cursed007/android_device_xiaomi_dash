#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Dash private and public images must retain platform verity defaults."""
from pathlib import Path
import re
import shlex
import struct
import sys
from zipfile import ZipFile


def require(ok, message):
    if not ok:
        raise ValueError(message)


def check_policy(board):
    flags = re.compile(r'--(?:set_hashtree_disabled_flag|flags)(?:[=\s]|$)')
    for line in board.splitlines():
        require(not flags.search(line.partition('#')[0]), 'Unexpected device AVB flags')
    require(re.search(r'^BOARD_AVB_ENABLE\s*:=\s*true\s*$', board, re.M),
            'Dash AVB must be enabled')


def check_header(data):
    require(len(data) == 256 and data[:4] == b'AVB0', 'Invalid AVB header')
    require(struct.unpack_from('>I', data, 28)[0] == 2, 'Expected SHA256_RSA4096')
    require(struct.unpack_from('>I', data, 120)[0] == 0, 'Expected AVB flags zero')


def check_package(path):
    with ZipFile(path) as z:
        for image in ('vbmeta', 'vbmeta_system', 'vbmeta_vendor'):
            entry = 'IMAGES/' + image + '.img'
            require(z.namelist().count(entry) == 1, 'Missing or duplicate ' + entry)
            with z.open(entry) as src:
                check_header(src.read(256))
        for line in z.read('META/misc_info.txt').decode().splitlines():
            key, _, value = line.partition('=')
            if key.startswith('avb_vbmeta') and key.endswith('_args'):
                require(all(item.split('=')[0] not in ('--flags', '--set_hashtree_disabled_flag')
                            for item in shlex.split(value)), 'Unexpected flags in ' + key)


if __name__ == '__main__':
    check_policy((Path(__file__).resolve().parents[1] / 'BoardConfig.mk').read_text())
    for path in sys.argv[1:]:
        check_package(path)
    print('Dash AVB policy passed for source and', len(sys.argv)-1, 'target-files archives')
