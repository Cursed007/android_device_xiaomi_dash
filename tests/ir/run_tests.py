# SPDX-License-Identifier: Apache-2.0
"""Build and run only the host tests, with temporary output below this directory."""
from pathlib import Path
import os
import subprocess
import tempfile

here = Path(__file__).resolve().parent
with tempfile.TemporaryDirectory(dir=here) as tmp:
    env = dict(os.environ, TMPDIR=tmp)
    exe = Path(tmp) / 'test_encoder'
    for mode, flags in (
        ('host', ['-O2']),
        ('ASan + UBSan', ['-O1', '-g', '-fno-omit-frame-pointer',
                          '-fsanitize=address,undefined', '-fno-sanitize-recover=all']),
    ):
        print(mode, flush=True)
        subprocess.run([env.get('CXX', 'clang++'), '-std=c++17', '-Wall', '-Wextra',
                        '-Wpedantic', '-Wconversion', '-Werror', '-pthread', *flags,
                        'encoder.cpp', 'test_encoder.cpp', '-o', exe],
                       cwd=here, env=env, check=True)
        subprocess.run([exe], cwd=tmp, env=env, check=True, timeout=30)
