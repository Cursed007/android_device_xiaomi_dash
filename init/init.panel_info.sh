#!/vendor/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Dash NT38771 exposes a single byte per node, usually without a newline.
read_code() {
    remaining=5
    while [ "$remaining" -gt 0 ]; do
        if code=$(cat "/sys/class/touch/touch_dev/$1" 2>/dev/null) && [ -n "$code" ]; then
            return 0
        fi
        remaining=$((remaining - 1))
        sleep 1
    done
    code=
}

# Ordinals are one-based. Each node accepts only a prefix of this alphabet.
decode_index() {
    value=UNKNOWN
    ordinal=0
    for symbol in 1 2 3 4 5 6 7 8 9 @ A B C D E F G H I P Q R S; do
        ordinal=$((ordinal + 1))
        [ "$ordinal" -le "$1" ] || break
        if [ "$symbol" = "$code" ]; then
            value=$ordinal
            break
        fi
    done
}

read_code panel_color
case "$code" in
    1) color=WHITE ;;
    2) color=BLACK ;;
    3) color=RED ;;
    4) color=YELLOW ;;
    5) color=GREEN ;;
    6) color=PINK ;;
    7) color=PURPLE ;;
    8) color=GOLDEN ;;
    9) color=SLIVER ;;
    @) color=GRAY ;;
    A) color=SLIVER_BLUE ;;
    B) color=CORAL_BLUE ;;
    *) color=UNKNOWN ;;
esac

read_code panel_vendor
decode_index 23
panel_vendor=$value
read_code panel_display
decode_index 12
display=$value
read_code touch_vendor
decode_index 5
touch_vendor=$value

# Publish only after sampling all four inputs. Report any failed property write
# to init while still attempting every independently available property.
status=0
setprop vendor.panel.color "$color" || status=1
setprop vendor.panel.vendor "$panel_vendor" || status=1
setprop vendor.panel.display "$display" || status=1
setprop vendor.panel.touch_vendor "$touch_vendor" || status=1
exit "$status"
