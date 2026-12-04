"""Build a Dash product using its pinned component checkouts on Linux."""
import argparse
import fcntl
import hashlib
import json
import os
import shutil
import subprocess
from pathlib import Path
from tempfile import NamedTemporaryFile, TemporaryDirectory

from profile_selection import PROFILE, selected_projects
from vendor_view import FILES, blob_id, vendor_mounts

HERE = Path(__file__).resolve().parent
DEVICE = HERE.parent


def git(project, *args):
    return subprocess.check_output(["git", "-C", project, *args], text=True).strip()


def sha(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def check_input(source, entry):
    head = git(source, "rev-parse", "HEAD")
    allowed = {entry["base"], entry.get("revision"), entry.get("accepted_input_revision")}
    if head not in allowed:
        raise ValueError(f"{source}: checkout differs from the reviewed crDroid 17 base")


def fetch_revision(project, entry):
    if "bundle" not in entry:
        return
    bundle = PROFILE / entry["bundle"]
    if sha(bundle) != entry["sha256"]:
        raise ValueError(f"Changed Git bundle for {entry['path']}")
    git(project, "bundle", "verify", bundle)
    git(project, "fetch", "--quiet", bundle, "refs/heads/dash-crdroid-17")
    if (git(project, "rev-parse", "FETCH_HEAD") != entry["revision"] or
            git(project, "rev-parse", "FETCH_HEAD^") != entry["base"]):
        raise ValueError(f"Unexpected commit in {bundle}")


def verified_checkout(build, state, entry):
    path = Path(entry["path"])
    source = build / path
    base = entry["base"]
    revision = entry.get("revision", base)
    check_input(source, entry)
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
            fetch_revision(staging, entry)
            git(staging, "checkout", "--quiet", "--detach", revision)
            staging.rename(destination)
    if git(destination, "rev-parse", "HEAD") != revision or git(destination, "status", "--porcelain"):
        raise ValueError(f"{destination}: existing private checkout has changed")
    for relative, expected in entry.get("files", {}).items():
        if sha(destination / relative) != expected:
            raise ValueError(f"{path}/{relative}: source mismatch")
    return destination


def prepare_in_place(build, state, entries, verify_only):
    if DEVICE != (build / "device/xiaomi/dash").resolve():
        raise ValueError("Run the selector from the device tree in this checkout")
    vendor = build / "vendor/xiaomi/dash"
    mounts = vendor_mounts(vendor, state / "vendor-overlay")
    switches = []
    for entry in entries:
        project = build / entry["path"]
        check_input(project, entry)
        revision = entry.get("revision", entry["base"])
        current = git(project, "rev-parse", "HEAD")
        if current != revision:
            fetch_revision(project, entry)
            changed = set(git(project, "diff", "--name-only", "HEAD", revision).splitlines())
            dirty = set(git(project, "diff", "--name-only", "HEAD").splitlines())
            dirty.update(git(project, "diff", "--cached", "--name-only").splitlines())
            if changed & dirty:
                raise ValueError(f"{project}: local edits conflict with selected revision")
            switches.append((project, revision))
        for name, expected in entry.get("files", {}).items():
            if current == revision:
                actual = sha(project / name)
            else:
                data = subprocess.check_output(["git", "-C", project, "show", f"{revision}:{name}"])
                actual = hashlib.sha256(data).hexdigest()
            if actual != expected:
                raise ValueError(f"Source mismatch: {project / name}")
    if verify_only and (switches or mounts):
        print(f"Verified inputs; building will switch {len(switches)} projects "
              f"and apply {len(mounts) // 3} vendor text changes", flush=True)
        return False
    for project, revision in switches:
        # Git preserves non-conflicting local edits and refuses conflicting ones.
        git(project, "switch", "--quiet", "--detach", "--no-overwrite-ignore", revision)
    for index in range(0, len(mounts), 3):
        _, patched, dest = mounts[index:index + 3]
        before, after = FILES[str(dest.relative_to(vendor))]
        if blob_id(dest.read_bytes()) != before:
            raise ValueError(f"{dest} changed during preparation")
        with NamedTemporaryFile(dir=dest.parent, delete=False) as tmp:
            temp = Path(tmp.name)
        try:
            shutil.copy(patched, temp)
            temp.chmod(dest.stat().st_mode & 0o777)
            os.replace(temp, dest)
        finally:
            temp.unlink(missing_ok=True)
    if any(
            blob_id((vendor / name).read_bytes()) != after for name, (_, after) in FILES.items()):
        raise ValueError("Vendor preparation failed")
    return True


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, required=True)
    parser.add_argument("--state", type=Path, required=True)
    parser.add_argument("--variant", choices=("userdebug", "user"), default="userdebug")
    parser.add_argument("--in-place", action="store_true",
                        help="Select reviewed revisions in this Android checkout without mount namespaces")
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    build, state = args.build.resolve(), args.state.resolve()
    if state == build or build in state.parents:
        parser.error("Place the private checkouts outside the Android build tree")
    state.mkdir(parents=True, exist_ok=True)
    lock = (state / "components.lock").open("a")
    fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
    entries = selected_projects(args.variant)
    if args.in_place:
        repo = build / ".repo"
        if not repo.is_dir():
            parser.error("--in-place requires an Android repo checkout")
        checkout_lock = (repo / "dash-components.lock").open("a")
        fcntl.flock(checkout_lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if not prepare_in_place(build, state, entries, args.verify_only):
            return
        subprocess.run(["python3", "-B", HERE / "check_view.py", build, args.variant], cwd=build, check=True)
        if not args.verify_only:
            subprocess.run(["bash", HERE / "build.sh", state, args.variant], cwd=build, check=True)
        return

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
