"""Check all selected components inside the same mount namespace used to build."""
import hashlib
import subprocess
import sys
from pathlib import Path
from profile_selection import selected_projects

build = Path(sys.argv[1])
device = build / "device/xiaomi/dash"
entries = selected_projects(sys.argv[2] if len(sys.argv) > 2 else "userdebug")
for entry in entries:
    source = build / entry["path"]
    head = subprocess.check_output(["git", "-C", source, "rev-parse", "HEAD"], text=True).strip()
    assert head == entry.get("revision", entry["base"]), source
    for relative, digest in entry.get("files", {}).items():
        assert hashlib.sha256((source / relative).read_bytes()).hexdigest() == digest, relative
    if "revision" not in entry:
        subprocess.run(["git", "-C", source, "diff", "--exit-code", "HEAD"], check=True)
print(f"Verified {len(entries)} project selections inside the Dash build view", flush=True)
