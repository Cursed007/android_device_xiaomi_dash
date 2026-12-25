#!/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Supply a directory with panel_color, panel_vendor, panel_display, touch_vendor.
# A node can instead have a suffix .atN for the Nth and subsequent seconds.
set -u
fixtures=${1:?expected a mock directory}
[ -d "$fixtures" ] || exit 2
tick=0
cat() {
    case "$1" in
        /sys/class/touch/touch_dev/panel_color|/sys/class/touch/touch_dev/panel_vendor|\
        /sys/class/touch/touch_dev/panel_display|/sys/class/touch/touch_dev/touch_vendor) ;;
        *) exit 3 ;;
    esac
    node=${1##*/}
    printf 'read %s %s\n' "$tick" "$node" >&3
    file=$fixtures/$node
    n=$tick
    while [ "$n" -gt 0 ]; do
        if [ -f "$file.at$n" ]; then
            file=$file.at$n
            break
        fi
        n=$((n - 1))
    done
    [ -f "$file" ] && command cat "$file"
}
sleep() {
    [ "$1" = 1 ] || exit 3
    tick=$((tick + 1))
    [ "$tick" -le 20 ] || exit 3
    printf 'wait %s\n' "$tick"
}
setprop() {
    [ "$#" = 2 ] || exit 3
    printf 'write %s %s %s\n' "$tick" "$1" "$2"
    [ "${FAIL_KEY:-}" != "$1" ]
}
exec 3>&1
. "$(dirname "$0")/../init/init.panel_info.sh"
