#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Offline X02 contract tests. No root, phone, live sysfs or Android property service."""
import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent
NODES = ["panel_color", "panel_vendor", "panel_display", "touch_vendor"]
PROPS = ["vendor.panel." + x for x in ("color", "vendor", "display", "touch_vendor")]
COLORS = "WHITE BLACK RED YELLOW GREEN PINK PURPLE GOLDEN SLIVER GRAY SLIVER_BLUE CORAL_BLUE".split()
ALPHABET = "123456789@ABCDEFGHIPQRS"
UNKNOWN = "UNKNOWN"
TM = ["2", "F", "6", "4"]
CSOT = ["2", "S", "B", "4"]
PANEL = ["BLACK", "16", "6", "4"]


class PanelTest(unittest.TestCase):
    def fixture(self, nodes, expected, waits=0, failure=None, delayed=None):
        with tempfile.TemporaryDirectory() as td:
            for node, val in {**dict(zip(NODES, nodes)), **(delayed or {})}.items():
                if val is not None:
                    Path(td, node).write_bytes(val.encode())
            p = subprocess.run([os.environ.get("TEST_SH", "/bin/sh"), str(ROOT/"run_panel_fixture.sh"), td],
                               env={"PATH":"/usr/bin:/bin", "LC_ALL":"C", "FAIL_KEY":failure or ""},
                               text=True, capture_output=True, timeout=4)
        self.assertEqual(p.returncode, int(bool(failure)), p.stderr + p.stdout)
        lines = p.stdout.splitlines()
        self.assertEqual(lines[-4:], [f"write {waits} {k} {v}" for k, v in zip(PROPS, expected)])
        trace = lines[:-4]
        self.assertEqual([s for s in trace if s.startswith("wait ")],
                         [f"wait {i}" for i in range(1, waits + 1)])
        reads = [s.split()[-1] for s in trace if s.startswith("read ")]
        self.assertEqual(list(dict.fromkeys(reads)), NODES)
        self.assertEqual(reads, sorted(reads, key=NODES.index))
        for node in NODES:
            self.assertLessEqual(reads.count(node), 5)
        return reads

    def test_single_owner(self):
        device = ROOT.parent
        dest = '$(TARGET_COPY_OUT_ODM)/etc/init.panel_info.sh'
        make = (device / 'device.mk').read_text()
        self.assertEqual(make.count(dest), 1)
        self.assertIn('$(LOCAL_PATH)/init/init.panel_info.sh:' + dest, make)
        self.assertNotIn('odm/etc/init.panel_info.sh',
                         (device / 'proprietary-files.txt').read_text())

    def test_kernel_panel_examples(self):
        self.fixture(TM, PANEL)
        self.fixture(CSOT, ["BLACK", "23", "12", "4"])
        self.fixture([x+"\n" for x in TM], PANEL)

    def test_entire_mapping_and_out_of_range(self):
        for n, code in enumerate(ALPHABET, 1):
            with self.subTest(code=code):
                values = [COLORS[n-1] if n<=12 else UNKNOWN, str(n),
                          str(n) if n<=12 else UNKNOWN, str(n) if n<=5 else UNKNOWN]
                self.assertEqual(self.fixture([code]*4, values), NODES)

    def test_malformed_values(self):
        for code in ["0", "J", "O", "T", "a", "11", "*", "?", " ", "1\n2", "$(false)", ";false"]:
            with self.subTest(code=code):
                self.assertEqual(self.fixture([code]*4, [UNKNOWN]*4), NODES)

    def test_first_vendor_read_zero(self):
        # NT38771 can return a nonempty '0' on a cold read.
        self.fixture(["2", "0", "B", "4"], ["BLACK",UNKNOWN,"12","4"])

    def test_each_node_absent_empty_and_delayed(self):
        for i, node in enumerate(NODES):
            for missing in (None, "", "\n"):
                with self.subTest(node=node, missing=missing):
                    nodes, values = TM.copy(), PANEL.copy()
                    nodes[i] = missing
                    values[i] = UNKNOWN
                    self.assertEqual(self.fixture(nodes, values, 5).count(node), 5)
                    self.assertEqual(self.fixture(nodes, PANEL, 4,
                                     delayed={node+".at4": TM[i]}).count(node), 5)
                    self.assertEqual(self.fixture(nodes, values, 5,
                                     delayed={node+".at5": TM[i]}).count(node), 5)

    def test_all_missing_or_empty(self):
        for token in (None, ""):
            self.assertEqual(len(self.fixture([token]*4, [UNKNOWN]*4, 20)), 20)

    def test_sequential_delays(self):
        files = {n+".at"+str((i+1)*2): v for i,(n,v) in enumerate(zip(NODES, TM))}
        self.assertEqual(self.fixture([None]*4, PANEL, 8, delayed=files),
                         [node for node in NODES for _ in range(3)])

    def test_setprop_failure_attempts_all_writes_then_fails(self):
        for bad in PROPS:
            self.fixture(CSOT, ["BLACK", "23", "12", "4"], failure=bad)


if __name__ == "__main__":
    unittest.main()
