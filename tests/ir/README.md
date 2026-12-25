<!-- SPDX-License-Identifier: Apache-2.0 -->
# Dash infrared encoder · host prototype

This C++17 experiment covers X05 and the simulated failures in X07 from the Dash test ledger. It produces a candidate PWM buffer in memory. It has no HAL entry point, device access, Android build rule or production carrier advertisement. The control build stays intact.

## Reproduce

From this directory, run

```sh
python3 -B run_tests.py
```

The runner uses `clang++` by default. Select an alternative C++17 compiler with `CXX`. The first build uses optimization and warnings as errors. The second enables AddressSanitizer and UndefinedBehaviorSanitizer with fatal diagnostics. Temporary build files stay in this directory and are removed after the run. The [recorded results](test.log) passed on arm64 macOS with Apple Clang 17.

## Source basis

- Android SDK 35, `android/hardware/ConsumerIrManager.java` lines 66–77, defines a synchronous request with a carrier in Hz and alternating on/off durations in microseconds. SDK 30's `com/android/server/ConsumerIrService.java` lines 71–87 rejects nonpositive intervals and totals above two seconds. This prototype follows the stricter SDK 35 wording and rejects exactly two seconds as well. These are local public SDK sources. Recheck the pinned Android 17 interface before integration.
- The Dash engineering plan identifies the Android 17 wrapper and AIDL at `a10a565d478b24e483d495cb2736f77f72756c56`. Device `device.mk` selects `android.hardware.ir-service.example` and `vendor.prop` selects the common legacy backend. No proprietary implementation was inspected.
- The open device modules at `4c16bbc25f04ea4072103900b4710ce605321d6a` supply the public driver contract. Under `drivers/misc/mediatek/irtx`, see `mtk_irtx.h` for controls and `mtk_irtx_pwm.c` lines 43–82, 183–260 and 299–322 for PWM settings, write handling and duty encoding. The register field types come from `drivers/misc/mediatek/include/mt-plat/mtk_pwm.h` lines 54–64. This is independent userspace code. No kernel implementation or proprietary library was copied.

## Model and limits

1. The mock accepts 30,000 through 60,000 Hz and 1 through 4,096 positive durations. These are provisional engineering limits. Measure the actual supported ranges before exposing a HAL. The first interval is a mark. Both odd and even counts are valid.
2. The driver starts at a duty of one high bit per three equal bit periods. Send the requested carrier and a separate duty value of `0x00010003`. For this fixed duty, the modeled clocks per bit equal `round(26,000,000 / (3 × Hz))`, with exact halves rounded upward. HDURATION and LDURATION would each hold one less than this value. A nominal 38 kHz gives 228 source clocks per bit and about 38,012 Hz. Quantization can put the realized frequency outside nominal endpoint values.
3. Round cumulative interval endpoints to the nearest full carrier cycle using the quantized period. Reject an interval that would disappear. Each represented edge differs from its ideal time by at most half a cycle in this model. Each mark uses a repeating high, low, low pattern. Spaces and word padding are low. LSB-first time order and active-high output are **unverified hardware assumptions**.
4. The mock packs whole 32-bit little-endian data words, then one little-endian word containing the requested total microseconds. The driver derives `BUF0_SIZE` from the total word count minus two. Its 16-bit field permits up to 65,536 data words. This envelope uses at most 11,285, plus the trailer. The signed microsecond value and the driver's extra 100 microseconds stay in range. Even when the final mark rounds up half a cycle, its high phase ends two thirds of a cycle before the rounded boundary. The driver may stop during idle padding.
5. The Dash sensor overlay selects PWM channel 0 and GPIO110. The common MT6991 DTS uses `pwm-data-invert = <0>` while the driver reads `pwm_data_invert`. The driver would invert the trailer along with the data if inversion were enabled. Confirm the effective live DT and polarity before a device test. This model supports only non-inverted input.

## Evidence still needed

The tests check golden words, exact and partial word ends, rounding ties, a 38 kHz burst, a maximum-duration request, a maximum-length array and a fixed pattern at all 30,001 integer input rates. An independent midpoint sampler checks every packed bit, including padding. Invalid requests never open the mock. Simulated open, control, write and short-write failures release the session. A concurrent request returns busy and the next valid request succeeds.

The driver's return count can mask an unsuccessful PWM setup, and the wrapper may ignore a backend failure. A passing host run cannot establish optical timing or safe electrical idle. The India control on 1798141314 reports the example service, common selection, mtk_irtx_pwm and a system-owned 0660 /dev/irtx labeled irtx_device. Complete X04 and X06 separately with the running control’s advertised ranges, the IR VTS target, a receiver trace and an agreed tolerance for carrier, duty, mark/space edges, repeats, suspend and idle. Keep a single packaging owner, isolate any physical experiment from the control and retain a rollback build.
