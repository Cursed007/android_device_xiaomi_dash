#!/system/bin/sh
# SPDX-License-Identifier: Apache-2.0
# Init starts this oneshot service asynchronously; failures leave recovery usable.

clock_now() {
    read -r clock_value ignored < /proc/uptime || return 1
    clock_seconds=${clock_value%.*}
    clock_fraction=${clock_value#*.}
    case "$clock_seconds" in ''|*[!0-9]*) return 1 ;; esac
    case "$clock_fraction" in [0-9][0-9]) ;; *) return 1 ;; esac
    now_cs=$((clock_seconds * 100 + 1${clock_fraction} - 100))
}

positive() {
    case "$1" in ''|*[!0-9]*) return 1 ;; esac
    [ "$1" -gt 0 ] 2>/dev/null
}

firmware_ready() {
    case "$1" in fw_ver=*", x_num="*", y_num="*) ;; *) return 1 ;; esac
    fields=${1#fw_ver=}
    fw=${fields%%,*}
    fields=${fields#*, x_num=}
    columns=${fields%%,*}
    rows=${fields#*, y_num=}
    [ "$1" = "fw_ver=$fw, x_num=$columns, y_num=$rows" ] || return 1
    positive "$fw" && positive "$columns" && positive "$rows"
}

input_ready() {
    for event in /sys/class/input/event*; do
        [ -r "$event/device/name" ] || continue
        read -r input_name < "$event/device/name" || continue
        [ "$input_name" = NVTCapacitiveTouchScreen ] || continue
        input_node=/dev/input/${event##*/}
        [ -c "$input_node" ] && [ -r "$input_node" ] && return 0
    done
    return 1
}

duration() {
    printf '%d.%02d' "$(($1 / 100))" "$(($1 % 100))"
}

clock_now || exit 1
deadline_cs=$((now_cs + 1000))
while clock_now && [ "$now_cs" -lt "$deadline_cs" ]; do
    remaining_cs=$((deadline_cs - now_cs))
    probe_cs=$remaining_cs
    [ "$probe_cs" -le 100 ] || probe_cs=100
    if [ -c /dev/xiaomi-touch ] && [ -r /dev/xiaomi-touch ] &&
            input_ready && [ -r /proc/nvt_fw_version ]; then
        status=$(/system/bin/timeout -s KILL "$(duration "$probe_cs")" \
                 /system/bin/cat /proc/nvt_fw_version 2>/dev/null)
        read_result=$?
        # A positive result arriving after the deadline must not launch anything.
        clock_now || break
        [ "$now_cs" -lt "$deadline_cs" ] || break
        if [ "$read_result" -eq 0 ] && firmware_ready "$status"; then
            exec /system/bin/touch_report_debug
        fi
    fi
    clock_now || break
    remaining_cs=$((deadline_cs - now_cs))
    [ "$remaining_cs" -gt 0 ] || break
    [ "$remaining_cs" -le 10 ] || remaining_cs=10
    /system/bin/sleep "$(duration "$remaining_cs")"
done
echo 'recovery-touch: controller readiness timed out; reporter was not started' >&2
exit 1
