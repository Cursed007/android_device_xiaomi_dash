# Dash component selection

The crDroid 17 device profile selects seven custom component revisions for userdebug and six for user from small Git bundles. Each bundle contains one normal Git commit based on the upstream revision in `crdroid-17/projects.json`. Wi-Fi and Settings provide network defaults and their controls. Bluetooth and frameworks/av implement LE stream handling and call routing. Stock TeleService loads DashPhoneFactory through its telephony_injection resource. A platform-signed Dash provider runs in the phone process. The device phone combines the saved user allowance with the IMS vote. Stock telephony retains the carrier vote and modem reconciliation. Lineage SDK coordinates charging modes. Soong and init provide the Xiaomi IMS boot jar qualification and the development build identity.

Safety Center and the recovery SELinux tooling use upstream revisions. The Dash product supplies the Safety Center resource and appends the seven touch labels during recovery ramdisk assembly. Those labels belong only in recovery.

## Build

Use Linux with Git, Python 3.11 or later and bubblewrap, in a checkout synced with the matching Dash local manifest. Run from the Android root, using a private state directory outside the source tree.

```sh
python3 device/xiaomi/dash/rom-integration/select_components.py --build . --state ../dash-component-test
```

Pass `--variant user` with its own state directory for a production-variant build using stock init. The default is `userdebug`.

Add `--verify-only` to check the complete source view without compiling. The selector creates normal Git checkouts in the state directory. It verifies the bundle, parent revision and file contents and mounts the selected sources read-only for this build. The selector also applies the recovery-touch and Wi-Fi vendor text changes inside the build view. It accepts the pinned vendor files either pristine or already patched. The existing Android output directory supplies the incremental build cache. Run one build at a time in that checkout. Use a fresh state directory for each release.

Inspect or develop a component using its private Git checkout, e.g. `git -C ../dash-component-test/components/frameworks/av show HEAD`. Develop in a separate branch or checkout so the verified state remains reproducible. To port to another ROM, compare its component revisions and APIs, and qualify a profile for that ROM. This profile is specific to crDroid 17.

On ServerHive and other hosts without mount namespaces, use the in-place mode in a checkout dedicated to the build. It selects the component commits with Git and updates the three vendor text files. It keeps those selections in the checkout after compilation. A repeat with the same profile reuses them. Use a directory outside the checkout for the receipt.

```sh
python3 -B device/xiaomi/dash/rom-integration/select_components.py \
    --build . --state ../dash-user-run --variant user --in-place --verify-only
python3 -B device/xiaomi/dash/rom-integration/select_components.py \
    --build . --state ../dash-user-run --variant user --in-place
```

For a clean compilation, set `OUT_DIR` to a new empty output directory before running the selector.

After building, run the resource regression inside the selected scope or point it at a completed Dash product.

```sh
python3 device/xiaomi/dash/rom-integration/tests/verify_safety_overlay.py --build .
```
