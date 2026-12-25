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

The first pass checks 2,399 vendor inputs, references, IMS, eUICC and graphics. The second checks all 19 firmware SHA-256 values and the generated OTA entries. The extractor refuses to clean a destination containing `radio`. Makefile regeneration verifies all 19 images before using that directory. Review the allocation sites and full input inventory again before changing versions.

The shared vendor userspace comes from Global. To check India OS4.0.1.0.XPLINXM separately, run `python3 -B device/xiaomi/dash/dash_firmware.py --india-reference "$INDIA_IMAGES"`. This command never copies images. The two sets have different modems, carrier data and country markers.

## Ownership and release checks

- The kernel build supplies the OSS kernel, modules and merged, wrapped DTB. The Global raw set supplies the single DTBO, DSP, TEE and regional firmware. It excludes preloader, LK, rotfw and the ROM-owned pvmfw. This exclusion leaves the existing early boot chain in place and requires separate proof for both slots.
- After a Linux build, use `python3 -B device/xiaomi/dash/dash_firmware.py --target-files "$TARGET_FILES_ZIP"`. Also verify the signed payload, final A/B inventory and every signed image. Check the assembled VINTF matrices, SELinux, kernel modules and storage budget. This script does not perform those checks.
- Keep R16 filename encryption and charging protection until upgrade testing. Validate DSP initialization, camera, NFC, fingerprint, USB and recovery. Verify the signed private Android and recovery USB credentials before any separately approved device test.
