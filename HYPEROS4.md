# Dash · Global OS4 extraction

Use a separate Android tree with a fresh vendor destination. This branch targets POCO X8 Pro Max OS4.0.2.0.XPLMIXM. It keeps the OSS kernel. It does not select a boot chain or a radio package.

From the Android root, set `DUMP` to the absolute path of the normalized stock dump. Include `mi_ext`, `odm`, `product`, `system`, `system_ext` and `vendor`. With the matching extract-utils and prebuilts in place, run

```sh
(cd device/xiaomi/dash && ./extract-files.py "$DUMP")
python3 -B device/xiaomi/dash/tests/test_hos4_extraction.py "$DUMP" vendor/xiaomi/dash
```

The check verifies the 2,401 source files, expected destinations and generated references, then checks IMS, the presigned eUICC app and eight GraphicBuffer allocations. Review changed binary hashes and call sites before retargeting. Verify the new library graph with Soong and the assembled device with checkvintf.

Keep the R16 firmware list for provenance. This extractor never registers it and refuses to clean a vendor directory containing `radio`. The generated tree omits all 21 prior firmware inputs, including DTBO, DSP, the engineering preloader and Fenrir LK. Do not install an OTA from this intermediate state. The new OSS audio routes, matching board data, firmware and upgrade path still need qualification.
