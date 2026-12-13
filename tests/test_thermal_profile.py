"""Verify Dash's interactive default and the stock profile used in doze."""
import json
import sys
from pathlib import Path

device = Path(__file__).resolve().parents[1]
config = Path(sys.argv[1]) if len(sys.argv) > 1 else device / "configs/power/powerhint.json"
hints = json.loads(config.read_text())
nodes = [n for n in hints["Nodes"] if n["Path"].endswith("/thermal_message/sconfig")]
assert len(nodes) == 1, "expected one owner of the Xiaomi thermal selector"
node = nodes[0]
assert node["Path"] == "/sys/devices/virtual/thermal/thermal_message/sconfig"
assert node["ResetOnInit"] and node["Values"][node["DefaultIndex"]] == "6"
actions = [a for a in hints["Actions"] if a.get("Node") == node["Name"]]
assert len(actions) == 1, "expected exactly one display-dependent thermal action"
action = actions[0]
assert action["PowerHint"] == "DISPLAY_INACTIVE"
assert action["Duration"] == 0, "hold until the display wakes"
assert action["Value"] == "0" and action["Value"] in node["Values"]
assert node["Comments"][node["Values"].index(action["Value"])] == "NORMAL"
tree = Path(sys.argv[2]) if len(sys.argv) > 2 else device
blobs = set((tree / "proprietary-files.txt").read_text().splitlines())
assert {"odm/etc/thermal-normal.conf", "odm/etc/thermal-nolimits.conf",
        "vendor/etc/thermal-map.conf"} <= blobs
print("PASS: display inactive selects stock Normal, wake restores scene 6")
