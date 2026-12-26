# Dash · Global OS4 integration

These inputs target POCO X8 Pro Max OS4.0.2.0.XPLMIXM with the Dash OSS kernel. They are for private build verification. **Do not flash this intermediate state.** It does not establish a supported bootloader or data migration path from R16 or from stock.

## Reproduce the vendor checkout

Use an empty vendor destination in a separate Android tree. Set `DUMP` to an absolute normalized stock dump containing `mi_ext`, `odm`, `product`, `system`, `system_ext` and `vendor`. Set `IMAGES` to the directory of raw Global images extracted from the same full OTA. From the Android root, use

```sh
device=device/xiaomi/dash
vendor=vendor/xiaomi/dash
(cd "$device" && ./extract-files.py "$DUMP")
python3 -B "$device/tests/test_hos4_extraction.py" "$DUMP" "$vendor"
python3 -B "$device/dash_firmware.py" --stock "$IMAGES" --stage "$vendor"
(cd "$device" && ./extract-files.py -m)
python3 -B "$device/tests/test_hos4_extraction.py" "$DUMP" "$vendor"
```

The first pass checks 2,396 vendor inputs, references, IMS, eUICC and graphics. The second checks all 19 firmware SHA-256 values and the generated OTA entries. The extractor refuses to clean a destination containing `radio`. Makefile regeneration verifies all 19 images before using that directory. Review the allocation sites and full input inventory again before changing versions.

The shared vendor userspace comes from Global. To check India OS4.0.1.0.XPLINXM separately, run `python3 -B device/xiaomi/dash/dash_firmware.py --india-reference "$INDIA_IMAGES"`. This command never copies images. The two sets have different modems, carrier data and country markers.

## OSS evaluation

The device tree owns the P2P and WPA supplicant overlays and the ODM panel helper. Keep the original vendor touchfeature service, init order, permissions and SELinux domain. Run `python3 -B tests/test_wifi_ownership.py` and `python3 -B tests/test_panel.py` here. Both run without a phone.

The panel helper implements the touch driver contract under `/sys/class/touch/touch_dev/`. Read each of the four codes in order, allowing five attempts with one second after each unsuccessful read for an absent or empty value. Preserve the original spelling of the color names, reserved gaps and UNKNOWN fallback. Attempt every property write and report a failure if any write fails. The helper makes no persistent changes. It supersedes the extracted Linux Foundation helper in this evaluation tree. The previous implementation remains in the OS4 control vendor commit `365a30eb1cda`.

Before adopting this variant, verify the built overlay hashes, the root-owned 0644 helper at `/odm/etc/init.panel_info.sh`, its file label and the service launch. Check the four properties, touch and brightness after cold boot and sleep on both panels. Repeat Wi-Fi connect, reconnect, disconnect wake and hotspot tests with real clients. Keep the existing consumer IR module selected until the hardware comparison passes.

## FrameMaster registration

Global OS4 declares `vendor.xiaomi.hardware.framemaster.IFrameMaster/default`
as AIDL V1 in the ODM manifest. Dash already ships its libraries. On build
`1798237485`, the DisplayFeature HAL tried to register the instance under
`default_android_service` and SELinux rejected the request. The device manifest
now owns this instance. Keep the stock ODM fragment out of the blob list to
avoid a duplicate declaration. Only the DisplayFeature HAL server may publish it.

Run these checks from the Android root before and after packaging.

```sh
python3 -B device/xiaomi/dash/tests/test_framemaster.py
python3 -B device/xiaomi/dash/tests/test_framemaster.py --compiled out/target/product/dash out/host/linux-x86/bin/sepolicy-analyze
```

Run the full VINTF compatibility check. On an enforcing boot, check this exact
service using `adb shell service check vendor.xiaomi.hardware.framemaster.IFrameMaster/default`.
Confirm registration, review startup denials and test refresh rate changes,
screen off and wake, and display color controls.

## Audio parser trial

The device tree now builds the 64-bit host and installs its init rule under
`system_ext`. The entry point is adapted from the Android Open Source Project
`frameworks/av/services/audioparameterparser/main.cpp` at `ed3905a8ac8f`.
Dash links the existing MediaTek adapter directly. Its factory registers the
default Binder instance once. Registration failure exits the host so init can
retry. Keep the adapter selection properties in sync with the library name.
The MediaTek audio HAL, vendor parser library, DSP firmware and tuning remain
stock. The host does not provide a fallback parser.

From the Android root, run these checks before building and after packaging.

```sh
python3 -B device/xiaomi/dash/tests/test_audio_parser.py
python3 -B device/xiaomi/dash/tests/test_audio_parser.py --product out/target/product/dash --evidence "$JOB/audio-files.json"
```

The first check compiles the entry point with stubbed registration and Binder.
The second compares the installed files with the Soong outputs and verifies
the factory import and export. Check all three hashes inside the OTA before
testing. On device, compare the running domain, service count, query responses,
call routes, recording and Bluetooth behavior against 1798203090.

## Ownership and release checks

- The kernel build supplies the OSS kernel, modules and merged, wrapped DTB. The Global raw set supplies the single DTBO, DSP, TEE and regional firmware. It excludes preloader, LK, rotfw and the ROM-owned pvmfw. This exclusion leaves the existing early boot chain in place and requires separate proof for both slots.
- After a Linux build, use `python3 -B device/xiaomi/dash/dash_firmware.py --target-files "$TARGET_FILES_ZIP"`. Also verify the signed payload, final A/B inventory and every signed image. Check the assembled VINTF matrices, SELinux, kernel modules and storage budget. This script does not perform those checks.
- Keep R16 filename encryption and charging protection until upgrade testing. Validate DSP initialization, camera, NFC, fingerprint, USB and recovery. Verify the signed private Android and recovery USB credentials before any separately approved device test.
