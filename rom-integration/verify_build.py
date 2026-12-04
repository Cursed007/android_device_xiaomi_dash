"""Keep a separate copy of the new OTA after checking the Dash device artifacts."""
import hashlib
import json
import subprocess
import sys
import zipfile
from pathlib import Path

state, start = Path(sys.argv[1]), int(sys.argv[2])
out = Path("out/target/product/dash")
overlay, = (out / "product/overlay").rglob("DashSafetyCenterOverlay.apk")
contexts = "system_ext_file_contexts"
normal = (out / "system_ext/etc/selinux" / contexts).read_text()
recovery = (out / "recovery/root" / contexts).read_text()
for rule in Path("device/xiaomi/dash/sepolicy/recovery/touch_file_contexts").read_text().splitlines():
    if rule and not rule.startswith("#"):
        assert recovery.splitlines().count(rule) == 1 and rule not in normal, rule
candidates = []
for path in out.glob("crDroidAndroid-*-dash-*.zip"):
    if path.stat().st_mtime < start:
        continue
    with zipfile.ZipFile(path) as archive:
        metadata = dict(line.split("=",1) for line in archive.read("META-INF/com/android/metadata").decode().splitlines() if "=" in line)
        if int(metadata["post-timestamp"]) >= start and "dash" in metadata["pre-device"].split("|"):
            assert archive.testzip() is None and archive.getinfo("payload.bin").file_size > 0
            candidates.append(path)
ota, = candidates
kept = state / ota.name
if kept.exists():
    raise FileExistsError(kept)
subprocess.run(["cp", "--reflink=auto", ota, kept], check=True)
with kept.open("rb") as stream:
    digest = hashlib.file_digest(stream, "sha256").hexdigest()
receipt = dict(ota=str(kept), bytes=kept.stat().st_size, sha256=digest, overlay=str(overlay),
               recovery_labels_checked=True, phone_tested=False)
(state/"ota.json").write_text(json.dumps(receipt, indent=2)+"\n")
print(json.dumps(receipt), flush=True)
