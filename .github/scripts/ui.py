#!/usr/bin/env python3
"""Tiny UI driver for the emulator test.

  ui.py has  TEXT            exit 0 if TEXT is on screen (substring of a view's text)
  ui.py wait TEXT [SECS]     wait until TEXT is on screen
  ui.py tap  TEXT [exact]    tap the view whose text contains (or equals) TEXT, scrolling down to find it
"""
import re
import subprocess
import sys
import time
import xml.etree.ElementTree as ET


def adb(*args):
    return subprocess.run(["adb", *args], capture_output=True, text=True).stdout


def nodes():
    for _ in range(3):
        adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        raw = adb("shell", "cat", "/sdcard/ui.xml")
        try:
            return list(ET.fromstring(raw[raw.index("<?xml"):] if "<?xml" in raw else raw).iter("node"))
        except Exception:
            time.sleep(1)
    return []


def find(text, exact=False):
    for n in nodes():
        t = n.get("text", "") or n.get("content-desc", "")
        if (t == text) if exact else (text in t):
            return n
    return None


def centre(n):
    x1, y1, x2, y2 = map(int, re.findall(r"\d+", n.get("bounds")))
    return (x1 + x2) // 2, (y1 + y2) // 2


def scroll(down=True):
    size = adb("shell", "wm", "size").split()[-1]
    w, h = map(int, size.split("x"))
    a, b = (int(h * 0.75), int(h * 0.3)) if down else (int(h * 0.3), int(h * 0.75))
    adb("shell", "input", "swipe", str(w // 2), str(a), str(w // 2), str(b), "400")
    time.sleep(1)


def main():
    cmd, text = sys.argv[1], sys.argv[2]
    if cmd == "has":
        sys.exit(0 if find(text) is not None else 1)
    if cmd == "wait":
        end = time.time() + float(sys.argv[3] if len(sys.argv) > 3 else 20)
        while time.time() < end:
            if find(text) is not None:
                sys.exit(0)
            time.sleep(2)
        sys.exit(1)
    if cmd == "tap":
        exact = len(sys.argv) > 3 and sys.argv[3] == "exact"
        for attempt in range(8):
            n = find(text, exact)
            if n is not None:
                x, y = centre(n)
                adb("shell", "input", "tap", str(x), str(y))
                time.sleep(1.5)
                sys.exit(0)
            scroll(down=attempt < 5)
        print(f"not found: {text}", file=sys.stderr)
        sys.exit(1)


main()
