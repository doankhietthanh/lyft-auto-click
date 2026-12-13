#!/bin/zsh
set -eu

repo="${0:A:h:h}"
analyzer="$repo/tools/phase0/analyze.py"
fixture="$repo/tests/fixtures/phase0"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
passed=0

assert_contains() {
    if ! print -r -- "$1" | grep -F -q -- "$2"; then
        print -u2 "FAIL: $3"
        print -u2 "  expected to find: $2"
        exit 1
    fi
    passed=$((passed + 1))
}

# Raw screencap frame: 16-byte header (w, h, format, colorspace) + RGBA pixels.
write_raw() {
    python3 -I -c '
import struct, sys
w, h, v = 40, 30, int(sys.argv[2])
open(sys.argv[1], "wb").write(struct.pack("<IIII", w, h, 1, 0) + bytes([v, v, v, 255]) * (w * h))
' "$1" "$2"
}

# --- Partial capture: broken popup dump, FLAG_SECURE, black frame --------------
cp -R "$fixture" "$work/partial"
write_raw "$work/partial/confirm_popup/screen.raw" 0
write_raw "$work/partial/ride_detail/screen.raw" 200
report="$(python3 -I "$analyzer" "$work/partial")"

assert_contains "$report" "Google Pixel 7 · Android 14 (SDK 34)" "device info is reported"
assert_contains "$report" '| SEARCH_AREA | map_search | ✅ 1 node | text ~' "Search this area found by text"
assert_contains "$report" 'có (cha +1, id `com.example.driver:id/search_area`)' "clickable parent of Search this area is reported"
assert_contains "$report" '| RIDE_CARD | ride_list | ✅ 1 node |' "price text marks a ride card"
assert_contains "$report" 'không → dùng gesture tap' "non-clickable ride card falls back to gesture tap"
assert_contains "$report" '| BTN_RESERVE | ride_detail | ✅ 1 node | id `com.example.driver:id/reserve_button` | có (node) |' "Reserve button selector uses resource-id"
assert_contains "$report" '| CONFIRM_POPUP | confirm_popup | không có node tree |' "broken XML is reported, not crashed on"
assert_contains "$report" '| RIDE_UNAVAILABLE | ride_unavailable | chưa chụp |' "skipped screen is reported"
assert_contains "$report" 'FLAG_SECURE: **CÓ**' "secure window is detected"
assert_contains "$report" 'Pixel gần đen: 100% → **ảnh chụp bị đen**' "black frame is detected"
assert_contains "$report" 'Pixel gần đen: 0%' "normal frame is not flagged"
assert_contains "$report" '**Phương án C**' "missing targets lead to option C"
assert_contains "$report" 'fallback ảnh **không khả thi**' "secure screen warns about vision fallback"

# --- Full capture: every target in the node tree -> option A --------------------
cp -R "$fixture" "$work/full"
hdr='<?xml version="1.0" encoding="UTF-8"?><hierarchy rotation="0">'
node='class="android.widget.TextView" package="com.example.driver" resource-id="" content-desc="" enabled="true" bounds="[0,0][10,10]"'
print -r -- "$hdr<node text=\"Reserve this ride?\" clickable=\"false\" $node/><node text=\"Reserve\" clickable=\"true\" $node/></hierarchy>" \
    > "$work/full/confirm_popup/ui.xml"
rm -f "$work/full/confirm_popup/windows.txt"
mkdir -p "$work/full/ride_unavailable"
print -r -- "$hdr<node text=\"\" content-desc=\"This ride is no longer available\" clickable=\"false\" class=\"android.view.View\" package=\"com.example.driver\" resource-id=\"\" enabled=\"true\" bounds=\"[0,0][10,10]\"/></hierarchy>" \
    > "$work/full/ride_unavailable/ui.xml"
report="$(python3 -I "$analyzer" "$work/full")"

assert_contains "$report" '| RIDE_UNAVAILABLE | ride_unavailable | ✅ 1 node | content-desc ~' "content-desc matches are found"
assert_contains "$report" '| BTN_CONFIRM | confirm_popup | ✅ 1 node | text ~ /^\s*(reserve\|confirm)\s*$/ |' "popup button is found and the regex pipe is escaped for the table"
assert_contains "$report" '**Phương án A**' "all targets found lead to option A"

# --- Usage errors ----------------------------------------------------------------
if python3 -I "$analyzer" "$work/does-not-exist" 2>/dev/null; then
    print -u2 "FAIL: missing directory must exit non-zero"
    exit 1
fi
passed=$((passed + 1))

print "phase0-analyze: $passed checks passed"
