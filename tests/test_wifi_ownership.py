# SPDX-License-Identifier: Apache-2.0
"""Dash owns both overlays. Do not extract a second copy on a stock refresh."""
import hashlib
from pathlib import Path
import unittest

DEVICE = Path(__file__).resolve().parents[1]
# OS4 control 1798141314. These are the two files actually installed on Dash IN.
CONTROL = {
    'p2p_supplicant_overlay.conf': 'df881d62fd400212f21e7f064e653ee32d9fcc46301158d272723ce627c71ea0',
    'wpa_supplicant_overlay.conf': '95907fc0f768fb753d8d03a39fd95a8421a5b752a65852ddc4264639cbb97294',
}


class WifiOwnership(unittest.TestCase):
    def test_device_owns_control_files(self):
        packages = (DEVICE / 'device.mk').read_text()
        inputs = (DEVICE / 'proprietary-files.txt').read_text()
        for name, expected in CONTROL.items():
            with self.subTest(overlay=name):
                path = DEVICE / 'configs' / 'wifi' / name
                self.assertEqual(hashlib.sha256(path.read_bytes()).hexdigest(), expected)
                self.assertEqual(path.read_text().splitlines().count('wowlan_triggers=disconnect'), 1)
                dest = f'$(TARGET_COPY_OUT_VENDOR)/etc/wifi/{name}'
                self.assertEqual(packages.count(dest), 1)
                self.assertIn(f'device/xiaomi/dash/configs/wifi/{name}:{dest}', packages)
                self.assertNotIn(f'vendor/etc/wifi/{name}', inputs)


if __name__ == '__main__':
    unittest.main()
