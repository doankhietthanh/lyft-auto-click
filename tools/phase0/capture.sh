#!/usr/bin/env bash
# Phase 0 spike: capture the accessibility node tree, a screenshot and window
# flags of each Lyft screen the auto-click flow touches, then run analyze.py.
#
# Usage:
#   tools/phase0/capture.sh                 # all screens, interactive
#   tools/phase0/capture.sh ride_detail     # only the named screens
#   ADB_SERIAL=xxxx tools/phase0/capture.sh # pick a device when several are attached
#
# Output: captures/phase0/<timestamp>/ (git-ignored: screenshots contain
# personal data such as addresses and earnings).
set -euo pipefail

script_dir="$(cd "$(dirname "$0")" && pwd)"
repo_dir="$(cd "$script_dir/../.." && pwd)"
out_dir="$repo_dir/captures/phase0/$(date +%Y%m%d-%H%M%S)"

all_screens="map_search ride_list ride_detail confirm_popup ride_unavailable"

describe() {
    case "$1" in
        map_search)       echo "Bản đồ, nút 'Search this area' đang hiện" ;;
        ride_list)        echo "Sau khi bấm Search this area, có ride (icon/giá \$) đang hiện" ;;
        ride_detail)      echo "Đã mở một ride, nút 'Reserve' đang hiện" ;;
        confirm_popup)    echo "Popup 'Reserve this ride?' đang mở (CHƯA bấm Confirm)" ;;
        ride_unavailable) echo "Thông báo 'This ride is no longer available' đang hiện" ;;
        *) return 1 ;;
    esac
}

adb_cmd() {
    if [ -n "${ADB_SERIAL:-}" ]; then
        adb -s "$ADB_SERIAL" "$@"
    else
        adb "$@"
    fi
}

die() { echo "ERROR: $*" >&2; exit 1; }

command -v adb >/dev/null 2>&1 || die "adb không có trong PATH (cài Android platform-tools)."
command -v python3 >/dev/null 2>&1 || die "python3 không có trong PATH."

screens="${*:-$all_screens}"
for s in $screens; do
    describe "$s" >/dev/null || die "Màn hình không hợp lệ: $s (hợp lệ: $all_screens)"
done

state="$(adb_cmd get-state 2>/dev/null || true)"
[ "$state" = "device" ] || die "Không thấy thiết bị ở trạng thái 'device'. Kiểm tra 'adb devices' (USB debugging, xác nhận RSA, ADB_SERIAL)."

mkdir -p "$out_dir"
echo "Lưu vào: $out_dir"

# Device facts: needed to scale swipe coordinates and pick minSdk/APIs.
{
    echo "model=$(adb_cmd shell getprop ro.product.model | tr -d '\r')"
    echo "manufacturer=$(adb_cmd shell getprop ro.product.manufacturer | tr -d '\r')"
    echo "android=$(adb_cmd shell getprop ro.build.version.release | tr -d '\r')"
    echo "sdk=$(adb_cmd shell getprop ro.build.version.sdk | tr -d '\r')"
    echo "wm_size=$(adb_cmd shell wm size | tr -d '\r' | tail -1)"
    echo "wm_density=$(adb_cmd shell wm density | tr -d '\r' | tail -1)"
} > "$out_dir/device.txt"
cat "$out_dir/device.txt"

# uiautomator refuses to dump while the screen keeps animating (map tiles,
# spinners); retry a few times before giving up on this screen.
dump_ui() {
    local dest="$1" attempt
    for attempt in 1 2 3 4 5; do
        if adb_cmd shell uiautomator dump /sdcard/phase0_ui.xml 2>&1 | grep -q "dumped to"; then
            adb_cmd pull /sdcard/phase0_ui.xml "$dest" >/dev/null
            adb_cmd shell rm -f /sdcard/phase0_ui.xml
            return 0
        fi
        echo "  uiautomator dump lỗi (lần $attempt), thử lại..." >&2
        sleep 0.5
    done
    return 1
}

capture_screen() {
    local name="$1" dir="$out_dir/$1" t0 t1
    mkdir -p "$dir"

    # Screenshot first: the UI tree dump can take a second and the screen
    # (e.g. a popup) may change meanwhile.
    t0=$(python3 -I -c 'import time; print(int(time.time()*1000))')
    adb_cmd exec-out screencap -p > "$dir/screen.png"
    t1=$(python3 -I -c 'import time; print(int(time.time()*1000))')
    echo "screencap_png_ms=$((t1 - t0))" > "$dir/timing.txt"

    # Raw frame lets analyze.py detect an all-black capture (FLAG_SECURE)
    # without image libraries.
    adb_cmd exec-out screencap > "$dir/screen.raw"

    adb_cmd shell dumpsys window windows > "$dir/windows.txt" 2>/dev/null || true
    adb_cmd shell dumpsys activity activities 2>/dev/null \
        | grep -E "topResumedActivity|mResumedActivity|ResumedActivity" > "$dir/activity.txt" || true

    t0=$(python3 -I -c 'import time; print(int(time.time()*1000))')
    if dump_ui "$dir/ui.xml"; then
        t1=$(python3 -I -c 'import time; print(int(time.time()*1000))')
        echo "uiautomator_dump_ms=$((t1 - t0))" >> "$dir/timing.txt"
    else
        echo "  KHÔNG dump được node tree cho $name (màn hình có thể đang animate liên tục)." >&2
    fi
}

for s in $screens; do
    echo
    echo "=== $s ==="
    echo "Mở màn hình: $(describe "$s")"
    printf "Enter để chụp, 's' để bỏ qua: "
    read -r answer
    if [ "$answer" = "s" ]; then
        echo "  bỏ qua $s"
        continue
    fi
    capture_screen "$s"
    echo "  đã lưu $out_dir/$s"
done

echo
python3 -I "$script_dir/analyze.py" "$out_dir" | tee "$out_dir/report.md"
echo
echo "Báo cáo: $out_dir/report.md"
