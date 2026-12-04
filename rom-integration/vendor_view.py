"""Materialize only the three vendor text edits required by the Dash product."""
import hashlib
from pathlib import Path
import subprocess

PATCH = Path(__file__).resolve().parent / "crdroid-17/vendor-dash.patch"
BASE = "40baa7101d3b48911574c59c495fc5065f2b98d6"
# Expected Git blob IDs before and after applying the patch.
FILES = {
    "Android.bp": ("1e871a047ffaaf85c16a566e397ac140d840aaba", "5a7a28bd56782997b687408de4f340da485a217a"),
    "proprietary/vendor/etc/wifi/p2p_supplicant_overlay.conf": ("deb9b5d3749efac60cede3120ce4b0ab9665bd3e", "0f3ba45bef2030ee546297a0fa2e22e66eeb82a8"),
    "proprietary/vendor/etc/wifi/wpa_supplicant_overlay.conf": ("545682568bf1abfc534b058ca1c2b5a3a2dfb484", "c64eeb343b74887e9abf4d61d89d499e18c778be"),
}


def blob_id(data):
    return hashlib.sha1(f"blob {len(data)}\0".encode() + data).hexdigest()


def vendor_mounts(vendor, scratch):
    head = subprocess.check_output(["git", "-C", vendor, "rev-parse", "HEAD"], text=True).strip()
    if head != BASE:
        raise ValueError(f"Unsupported Dash vendor revision: {head}")
    subprocess.run(["git", "init", "--quiet", scratch], check=True)
    mounts = []
    for name, (before, after) in FILES.items():
        original = vendor / name
        data = original.read_bytes()
        current = blob_id(data)
        if current == after:
            continue
        if current != before:
            raise ValueError(f"Unexpected Dash vendor contents: {name}")
        patched = scratch / name
        patched.parent.mkdir(parents=True, exist_ok=True)
        patched.write_bytes(data)
        subprocess.run(["git", "-C", scratch, "apply", "--include=" + name, PATCH], check=True)
        if blob_id(patched.read_bytes()) != after:
            raise ValueError(f"Vendor patch produced unexpected contents: {name}")
        mounts.extend(["--ro-bind", patched, original])
    return mounts
