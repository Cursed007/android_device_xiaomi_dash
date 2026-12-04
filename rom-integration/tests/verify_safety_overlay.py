"""Test the Dash Safety Center overlay against a built Android checkout on Linux."""
import argparse
import hashlib
import json
import re
import subprocess
import tempfile
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET


PROJECT = Path("packages/modules/Permission")
SOURCE = Path("SafetyCenter/Resources/res/raw-v37/safety_center_config.xml")
REVISION = "6a48230452a7f839ee222ce4ee185046c7dd10b2"
NEW_SOURCES = {"AdvancedProtection", "AdvancedProtectionIssueSource"}
TARGET_RAW = "res/raw-v37/safety_center_config.xml"
OVERLAY_RAW = "res/raw-v37/dash_safety_center_config.xml"
MODULE = "DashSafetyCenterOverlay"


def run(*args, cwd=None):
    return subprocess.check_output(args, cwd=cwd, text=True).strip()


def sources(xml):
    groups = ET.fromstring(xml).findall("./safety-sources-config/safety-sources-group")
    result = {}
    for group in groups:
        for source in group:
            key = source.attrib["id"]
            assert key not in result, key
            result[key] = (group.attrib, source.tag, source.attrib)
    return result


def verify_selection(device, temp, original, replacement):
    source = temp / PROJECT / SOURCE
    source.parent.mkdir(parents=True)
    makefile = temp / "Makefile"
    makefile.write_text(
        f"include {device}/lineage_dash.mk\n"
        "probe:\n\t@echo $(filter DashSafetyCenterOverlay,$(PRODUCT_PACKAGES))\n"
    )
    results = {}
    for case, contents in (
        ("upstream", original), ("already_fixed", replacement),
        ("changed", original + b"\n"), ("absent", None),
    ):
        if contents is None:
            source.unlink()
        else:
            source.write_bytes(contents)
        selected = run("make", "-s", "--no-print-directory", "-f", makefile, "probe", cwd=temp)
        assert selected == (MODULE if case == "upstream" else ""), (case, selected)
        results[case] = bool(selected)
    return results


def verify_mapping(idmap, target, overlay, temp, replacement):
    mapping = temp / (target.name + ".idmap")
    run(idmap, "create", "--target-apk-path", target, "--overlay-apk-path", overlay,
        "--idmap-path", mapping, "--policy", "public", "--policy", "product")
    results = {}
    for config, cookie, path in (
        ("v36", 0, "res/raw-v36/safety_center_config.xml"),
        ("v37", 1, OVERLAY_RAW),
        ("en-rIN-v37", 1, OVERLAY_RAW),
    ):
        lookup = run(idmap, "lookup", "--idmap-path", mapping, "--config", config,
                     "--resid", "com.android.safetycenter.resources:raw/safety_center_config")
        assert f"cookie={cookie} " in lookup and path in lookup, lookup
        with zipfile.ZipFile(overlay if cookie else target) as apk:
            content = apk.read(path)
        if cookie:
            assert content == replacement
        results[config] = path
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--build", type=Path, required=True)
    parser.add_argument("--device", type=Path, default=Path(__file__).resolve().parents[2])
    args = parser.parse_args()
    root, device = args.build.resolve(), args.device.resolve()
    module = device / "overlay" / MODULE
    product = root / "out/target/product/dash"
    tools = root / "out/host/linux-x86/bin"
    original = subprocess.check_output(["git", "-C", root / PROJECT, "show", f"{REVISION}:{SOURCE}"])
    replacement = (module / "res/raw-v37/dash_safety_center_config.xml").read_bytes()
    old, new = sources(original), sources(replacement)
    assert new.keys() - old.keys() == NEW_SOURCES
    assert all(new.get(key) == value for key, value in old.items())
    for key in NEW_SOURCES:
        attrs = new[key][2]
        assert attrs["packageName"] == "com.google.android.gms" and attrs["packageCertificateHashes"]
    projects = json.loads((device / "rom-integration/crdroid-17/projects.json").read_text())
    entries = [p for p in projects if "revision" in p]
    assert all(entry["path"] != str(PROJECT) for entry in entries)
    target, = (product / "apex/com.android.permission").rglob("SafetyCenterResources.apk")
    assert not (product / "product/overlay/config/config.xml").exists(), "Review product overlay enablement"
    min_sdk = re.search(r'min_sdk_version:\s*"(\d+)"', (module / "Android.bp").read_text())[1]
    with tempfile.TemporaryDirectory() as folder:
        temp = Path(folder)
        selection = verify_selection(device, temp, original, replacement)
        overlay = temp / "overlay.apk"
        run(tools / "aapt2", "compile", "--dir", module / "res", "-o", temp / "res.zip")
        run(tools / "aapt2", "link", "--no-resource-removal", "--no-resource-deduping",
            "--min-sdk-version", min_sdk, "--target-sdk-version", "37",
            "-I", product / "system/framework/framework-res.apk", "--manifest",
            module / "AndroidManifest.xml", "-o", overlay, temp / "res.zip")
        fixture = temp / "upstream-resource-fixture.apk"
        with zipfile.ZipFile(target) as apk, zipfile.ZipFile(fixture, "w") as out:
            assert apk.read(TARGET_RAW) in (original, replacement)
            for item in apk.infolist():
                out.writestr(item, original if item.filename == TARGET_RAW else apk.read(item))
        resolved = {apk.name: verify_mapping(tools / "idmap2", apk, overlay, temp, replacement)
                    for apk in (target, fixture)}
    print(json.dumps({
        "product_selection": selection,
        "upstream_sha256": hashlib.sha256(original).hexdigest(),
        "overlay_xml_sha256": hashlib.sha256(replacement).hexdigest(),
        "original_sources_preserved": len(old), "controls_added": sorted(NEW_SOURCES),
        "actual_apk_sha256": hashlib.sha256(target.read_bytes()).hexdigest(),
        "resolved_resources": resolved, "shared_project_count": len(entries),
        "shared_postimages": sum(len(e["files"]) for e in entries),
        "device_runtime_tested": False,
    }, indent=2))


if __name__ == "__main__":
    main()
