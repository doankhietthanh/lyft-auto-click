#!/usr/bin/env python3
"""Copy Phase 0 `ui.xml` dumps into committed test fixtures with personal data
removed. Only known Lyft UI labels and price ranges are kept; every other text
and content-desc (addresses, rider names, times, policy text) becomes REDACTED.

Usage: sanitize.py <capture-dir> <output-dir>
Writes <output-dir>/<screen>.xml for each screen found.
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

SCREENS = ["map_search", "ride_list", "ride_detail", "confirm_popup", "ride_unavailable"]
KEEP_EXACT = {
    "Back", "Scheduled Rides", "Airport", "Date", "Time", "Move to your location",
    "Search this area", "Toggle panel", "Available rides", "Early access",
    "Move map to search for rides", "Dismiss", "Reserve", "Reserve this ride?",
    "Important details", "View policy", "Verified",
}
KEEP_PATTERNS = [
    re.compile(r"^\d+ rides? available$"),
    re.compile(r"^Your rides \(\d+\)$"),
    re.compile(r"^\$\d+(-\$\d+)?$"),
    re.compile(r"^Showing a Map created with MapLibre"),
    re.compile(r"no longer available", re.IGNORECASE),
]


def keep(value):
    if not value:
        return True
    return value in KEEP_EXACT or any(p.search(value) for p in KEEP_PATTERNS)


def sanitize(src, dst):
    tree = ET.parse(str(src))
    redacted = 0
    for node in tree.getroot().iter("node"):
        for attr in ("text", "content-desc"):
            value = node.get(attr)
            if value and not keep(value):
                node.set(attr, "REDACTED")
                redacted += 1
            elif attr == "content-desc" and value and value.startswith("Showing a Map"):
                node.set(attr, "Showing a Map created with MapLibre.")
    dst.parent.mkdir(parents=True, exist_ok=True)
    tree.write(str(dst), encoding="utf-8", xml_declaration=True)
    return redacted


def main(argv):
    if len(argv) != 3:
        print("Usage: sanitize.py <capture-dir> <output-dir>", file=sys.stderr)
        return 2
    src_dir, out_dir = Path(argv[1]), Path(argv[2])
    for screen in SCREENS:
        src = src_dir / screen / "ui.xml"
        if src.exists():
            n = sanitize(src, out_dir / ("%s.xml" % screen))
            print("%s: %d giá trị đã che" % (screen, n))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
