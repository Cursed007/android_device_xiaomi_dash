#!/usr/bin/env bash
# Compile with the provider's normal Android build setup and keep a unique OTA receipt.
set -e
state=$1
variant=${2:-userdebug}
case "$variant" in user|userdebug) ;; *) exit 2 ;; esac
ulimit -Sn 65536
start=$(date +%s)
source build/envsetup.sh || exit $?
breakfast dash "$variant" || exit $?
[[ ${TARGET_PRODUCT:-} == lineage_dash && ${TARGET_BUILD_VARIANT:-} == "$variant" ]]
product_out=$(get_build_var PRODUCT_OUT)
mka -j32 bacon
python3 -B device/xiaomi/dash/rom-integration/verify_build.py "$state" "$start" "$product_out" "$variant"
