#!/usr/bin/env python3
"""Phase 0 analyzer: decide whether the Android app can detect every Lyft
target from the accessibility node tree (option A) or also needs screenshot
template matching (option C).

Reads a capture directory written by capture.sh:
    <dir>/device.txt
    <dir>/<screen>/ui.xml, screen.raw, windows.txt, activity.txt, timing.txt
and prints a Markdown report. Standard library only (Python 3.9+).
"""
import re
import struct
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

# target -> (screen where it must be found, regex on text/content-desc)
TARGETS = [
    ("SEARCH_AREA", "map_search", r"search\s+this\s+area"),
    ("RIDE_CARD", "ride_list", r"\$\s?\d"),
    ("BTN_RESERVE", "ride_detail", r"^\s*reserve\s*$"),
    ("CONFIRM_POPUP", "confirm_popup", r"reserve\s+this\s+ride"),
    ("BTN_CONFIRM", "confirm_popup", r"^\s*(reserve|confirm)\s*$"),
    ("RIDE_UNAVAILABLE", "ride_unavailable", r"no\s+longer\s+available"),
]
SCREENS = ["map_search", "ride_list", "ride_detail", "confirm_popup", "ride_unavailable"]
MAX_MATCHES_SHOWN = 5


def read_kv(path):
    data = {}
    if path.exists():
        for line in path.read_text(errors="replace").splitlines():
            if "=" in line:
                key, value = line.split("=", 1)
                data[key.strip()] = value.strip()
    return data


def load_tree(path):
    """Return (nodes, parent_of) or (None, None) when the dump is missing/broken."""
    if not path.exists():
        return None, None
    try:
        root = ET.parse(str(path)).getroot()
    except ET.ParseError:
        return None, None
    parent_of = {}
    for parent in root.iter():
        for child in parent:
            parent_of[child] = parent
    nodes = [n for n in root.iter("node")]
    return nodes, parent_of


def label_of(node):
    return node.get("text") or node.get("content-desc") or ""


def clickable_target(node, parent_of):
    """The node an AccessibilityService would ACTION_CLICK: itself or the
    nearest clickable ancestor."""
    cur, depth = node, 0
    while cur is not None and cur.tag == "node":
        if cur.get("clickable") == "true":
            return cur, depth
        cur = parent_of.get(cur)
        depth += 1
    return None, None


def find_matches(nodes, parent_of, pattern):
    regex = re.compile(pattern, re.IGNORECASE)
    matches = []
    for node in nodes:
        source = None
        if regex.search(node.get("text") or ""):
            source = "text"
        elif regex.search(node.get("content-desc") or ""):
            source = "content-desc"
        if source is None:
            continue
        target, depth = clickable_target(node, parent_of)
        matches.append({
            "label": label_of(node).replace("\n", " ")[:60],
            "source": source,
            "resource_id": node.get("resource-id") or "",
            "class": (node.get("class") or "").rsplit(".", 1)[-1],
            "bounds": node.get("bounds") or "",
            "clickable": target is not None,
            "click_depth": depth,
            "click_id": (target.get("resource-id") or "") if target is not None else "",
            "enabled": node.get("enabled") == "true",
        })
    return matches


def tree_stats(nodes):
    packages = sorted({n.get("package") for n in nodes if n.get("package")})
    classes = {}
    for n in nodes:
        cls = (n.get("class") or "").rsplit(".", 1)[-1]
        classes[cls] = classes.get(cls, 0) + 1
    top_classes = sorted(classes.items(), key=lambda kv: -kv[1])[:5]
    return {
        "nodes": len(nodes),
        "with_text": sum(1 for n in nodes if n.get("text")),
        "with_desc": sum(1 for n in nodes if n.get("content-desc")),
        "with_id": sum(1 for n in nodes if n.get("resource-id")),
        "clickable": sum(1 for n in nodes if n.get("clickable") == "true"),
        "packages": packages,
        "top_classes": top_classes,
    }


def black_ratio(path):
    """Share of near-black pixels in a raw `screencap` frame, or None."""
    if not path.exists():
        return None
    raw = path.read_bytes()
    if len(raw) < 16:
        return None
    width, height, _fmt = struct.unpack_from("<III", raw, 0)
    pixels = width * height
    if pixels == 0 or len(raw) < pixels * 4:
        return None
    header = len(raw) - pixels * 4  # 12 bytes on old Android, 16 on 10+
    step = max(1, pixels // 20000)
    dark = total = 0
    for i in range(0, pixels, step):
        off = header + i * 4
        r, g, b = raw[off], raw[off + 1], raw[off + 2]
        total += 1
        if r + g + b < 24:
            dark += 1
    return dark / total if total else None


def foreground(activity_txt):
    if not activity_txt.exists():
        return ""
    m = re.search(r"([a-zA-Z0-9_.]+)/([a-zA-Z0-9_.$]+)", activity_txt.read_text(errors="replace"))
    return m.group(0) if m else ""


def secure_windows(windows_txt, package):
    """Window titles of `package` that carry FLAG_SECURE."""
    if not windows_txt.exists() or not package:
        return []
    text = windows_txt.read_text(errors="replace")
    blocks = re.split(r"\n\s*Window #\d+", text)
    found = []
    for block in blocks:
        head = block.strip().splitlines()[0] if block.strip() else ""
        if package in head and re.search(r"\bSECURE\b", block):
            found.append(head[:100])
    return found


def analyze(capture_dir):
    out = []
    device = read_kv(capture_dir / "device.txt")
    out.append("# Phase 0 report — `%s`" % capture_dir.name)
    out.append("")
    if device:
        out.append("**Thiết bị:** %s %s · Android %s (SDK %s) · %s · %s" % (
            device.get("manufacturer", "?"), device.get("model", "?"),
            device.get("android", "?"), device.get("sdk", "?"),
            device.get("wm_size", "?"), device.get("wm_density", "?")))
        out.append("")

    trees = {}
    out.append("## Từng màn hình")
    out.append("")
    any_secure = False
    for screen in SCREENS:
        sdir = capture_dir / screen
        if not sdir.is_dir():
            out.append("### %s — chưa chụp" % screen)
            out.append("")
            continue
        nodes, parent_of = load_tree(sdir / "ui.xml")
        trees[screen] = (nodes, parent_of)
        fg = foreground(sdir / "activity.txt")
        package = fg.split("/")[0] if fg else ""
        secure = secure_windows(sdir / "windows.txt", package)
        ratio = black_ratio(sdir / "screen.raw")
        timing = read_kv(sdir / "timing.txt")
        any_secure = any_secure or bool(secure) or (ratio is not None and ratio > 0.98)

        out.append("### %s" % screen)
        out.append("")
        out.append("- Foreground: `%s`" % (fg or "?"))
        out.append("- FLAG_SECURE: %s" % ("**CÓ** (%s)" % "; ".join(secure) if secure else "không thấy"))
        if ratio is not None:
            verdict = " → **ảnh chụp bị đen**" if ratio > 0.98 else ""
            out.append("- Pixel gần đen: %.0f%%%s" % (ratio * 100, verdict))
        if timing:
            out.append("- Thời gian: " + ", ".join("%s=%s" % kv for kv in sorted(timing.items())))
        if nodes is None:
            out.append("- Node tree: **không có** (dump lỗi hoặc thiếu ui.xml)")
        else:
            st = tree_stats(nodes)
            out.append("- Node tree: %d node · %d có text · %d có content-desc · %d có resource-id · %d clickable" % (
                st["nodes"], st["with_text"], st["with_desc"], st["with_id"], st["clickable"]))
            out.append("- Packages: %s" % ", ".join("`%s`" % p for p in st["packages"]))
            out.append("- Class nhiều nhất: %s" % ", ".join("%s×%d" % kv for kv in st["top_classes"]))
        out.append("")

    out.append("## Target → selector")
    out.append("")
    out.append("| Target | Màn hình | Kết quả | Selector đề xuất | Click được (ACTION_CLICK) |")
    out.append("| --- | --- | --- | --- | --- |")
    missing, details = [], []
    for name, screen, pattern in TARGETS:
        nodes, parent_of = trees.get(screen, (None, None))
        if nodes is None:
            state = "chưa chụp" if screen not in trees else "không có node tree"
            out.append("| %s | %s | %s | — | — |" % (name, screen, state))
            missing.append(name)
            continue
        matches = find_matches(nodes, parent_of, pattern)
        if not matches:
            out.append("| %s | %s | ❌ không thấy | cần template ảnh | — |" % (name, screen))
            missing.append(name)
            continue
        best = matches[0]
        selector = "%s ~ /%s/" % (best["source"], pattern.replace("|", "\\|"))
        if best["resource_id"]:
            selector = "id `%s`" % best["resource_id"]
        click = "có (node)" if best["click_depth"] == 0 else (
            "có (cha +%d%s)" % (best["click_depth"], ", id `%s`" % best["click_id"] if best["click_id"] else "")
            if best["clickable"] else "không → dùng gesture tap")
        out.append("| %s | %s | ✅ %d node | %s | %s |" % (name, screen, len(matches), selector, click))
        details.append((name, matches))

    if details:
        out.append("")
        out.append("### Chi tiết node khớp")
        for name, matches in details:
            out.append("")
            out.append("**%s**" % name)
            out.append("")
            for m in matches[:MAX_MATCHES_SHOWN]:
                out.append("- `%s` (%s) · class `%s` · id `%s` · bounds `%s` · enabled=%s" % (
                    m["label"], m["source"], m["class"], m["resource_id"] or "-", m["bounds"], m["enabled"]))
            if len(matches) > MAX_MATCHES_SHOWN:
                out.append("- … và %d node khác" % (len(matches) - MAX_MATCHES_SHOWN))

    out.append("")
    out.append("## Kết luận")
    out.append("")
    if not trees:
        out.append("Chưa có màn hình nào được chụp.")
    elif not missing:
        out.append("**Phương án A** (chỉ AccessibilityService): mọi target đều tìm được qua node tree. "
                   "Không cần MediaProjection/OpenCV.")
    else:
        out.append("**Phương án C** (Hybrid): các target sau cần template ảnh hoặc chụp lại: %s." % ", ".join(missing))
        if any_secure:
            out.append("")
            out.append("⚠️ Có dấu hiệu FLAG_SECURE / ảnh chụp đen: MediaProjection sẽ không thấy nội dung → "
                       "fallback ảnh **không khả thi** trên màn hình đó.")
    out.append("")
    out.append("_Lưu ý: `uiautomator dump` gần đúng với những gì AccessibilityService thấy; "
               "service bật `flagIncludeNotImportantViews` có thể thấy thêm node._")
    return "\n".join(out)


def main(argv):
    if len(argv) != 2:
        print("Usage: analyze.py <capture-dir>", file=sys.stderr)
        return 2
    capture_dir = Path(argv[1])
    if not capture_dir.is_dir():
        print("Không phải thư mục: %s" % capture_dir, file=sys.stderr)
        return 2
    print(analyze(capture_dir))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
