"""Build a Dash product using its pinned component checkouts on Linux."""
import argparse
import fcntl
import hashlib
import json
import os
import subprocess
from pathlib import Path
from tempfile import TemporaryDirectory

from profile_selection import PROFILE, selected_projects
from vendor_view import vendor_mounts

HERE = Path(__file__).resolve().parent
DEVICE = HERE.parent


def git(project, *args):
    return subprocess.check_output(["git", "-C", project, *args], text=True).strip()


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verified_checkout(build, state, entry):
    path = Path(entry["path"])
    source = build / path
    base = entry["base"]
    revision = entry.get("revision", base)
    if git(source, "rev-parse", "HEAD") not in {base, revision, entry.get("accepted_input_revision")}:
        raise ValueError(f"{path}: checkout differs from the reviewed crDroid 17 base")
    destination = state / "components" / path
    if not destination.exists():
        destination.parent.mkdir(parents=True, exist_ok=True)
        with TemporaryDirectory(dir=destination.parent, prefix=".dash-checkout-") as directory:
            staging = Path(directory)/"source"
            staging.mkdir()
            git(staging, "init", "--quiet")
            objects = git(source, "rev-parse", "--path-format=absolute", "--git-path", "objects")
            (staging / ".git/objects/info/alternates").write_text(objects + "\n")
            git(staging, "update-ref", "refs/heads/upstream", base)
            if "bundle" in entry:
                bundle = PROFILE / entry["bundle"]
                if sha(bundle) != entry["sha256"]:
                    raise ValueError(f"Changed Git bundle for {path}")
                git(staging, "bundle", "verify", bundle)
                git(staging, "fetch", "--quiet", bundle, "refs/heads/dash-crdroid-17")
                assert git(staging, "rev-parse", "FETCH_HEAD") == revision
                assert git(staging, "rev-parse", revision + "^") == base
            git(staging, "checkout", "--quiet", "--detach", revision)
            staging.rename(destination)
    if git(destination, "rev-parse", "HEAD") != revision or git(destination, "status", "--porcelain"):
        raise ValueError(f"{destination}: existing private checkout has changed")
    for relative, expected in entry.get("files", {}).items():
        if sha(destination / relative) != expected:
            raise ValueError(f"{path}/{relative}: source mismatch")
    return destination


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, required=True)
    parser.add_argument("--state", type=Path, required=True)
    parser.add_argument("--variant", choices=("userdebug", "user"), default="userdebug")
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    build, state = args.build.resolve(), args.state.resolve()
    if state == build or build in state.parents:
        parser.error("Place the private checkouts outside the Android build tree")
    state.mkdir(parents=True, exist_ok=True)
    lock = (state / "components.lock").open("a")
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    entries = selected_projects(args.variant)
    mounts = []
    checks = {}
    for entry in entries:
        source = build / entry["path"]
        private = verified_checkout(build, state, entry)
        mounts.extend(["--ro-bind", private, source])
        checks[entry["path"]] = git(private, "rev-parse", "HEAD")
    # Place the complete Dash device source in the same isolated view.
    original_device = build / "device/xiaomi/dash"
    mounts.extend(["--ro-bind", DEVICE, original_device])
    mounts.extend(vendor_mounts(build / "vendor/xiaomi/dash", state / "vendor-overlay"))
    (state / "components.json").write_text(json.dumps(checks, indent=2) + "\n")
    runner = ["bwrap", "--die-with-parent", "--bind", "/", "/", "--dev", "/dev", *mounts, "--chdir", build, "--"]
    verify = original_device / "rom-integration/check_view.py"
    subprocess.run([*runner, "python3", "-B", verify, build, args.variant], check=True)
    if not args.verify_only:
        # Preserve the provider's normal envsetup/breakfast build environment.
        subprocess.run([*runner, "bash", original_device / "rom-integration/build.sh", state, args.variant], check=True)


if __name__ == "__main__":
    main()
