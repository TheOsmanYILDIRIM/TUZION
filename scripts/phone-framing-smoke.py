"""UI-only emulator regression: real SAF selection, framing, cancellation and apply.
No test-only app interfaces or writes to production preferences.
"""
import pathlib
import re
import struct
import subprocess
import time
import xml.etree.ElementTree as ET
import zlib

OUT = pathlib.Path("smoke-output")
PACKAGE = "io.github.theosmanyildirim.tuzion"
PREF = "shared_prefs/tuzion_selection_v1.xml"

def adb(*args, check=True):
    return subprocess.run(["adb", *args], check=check, capture_output=True).stdout

def shot(name):
    (OUT / (name + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))

def dump(name):
    for _ in range(3):
        adb("shell", "uiautomator", "dump", "/sdcard/tuzion-phone.xml", check=False)
        raw = adb("shell", "cat", "/sdcard/tuzion-phone.xml", check=False)
        try:
            doc = ET.fromstring(raw)
            (OUT / (name + ".xml")).write_bytes(raw)
            return doc
        except ET.ParseError:
            time.sleep(1)
    raise AssertionError("No valid UI hierarchy: " + name)

def wait_node(labels, name, package=None, seconds=30):
    labels = [s.casefold() for s in labels]
    until = time.monotonic() + seconds
    while time.monotonic() < until:
        doc = dump(name)
        for n in doc.iter("node"):
            if package and n.get("package") != package:
                continue
            attrs = [n.get("text", "").casefold(), n.get("content-desc", "").casefold()]
            if any(s in attrs for s in labels):
                bounds = list(map(int, re.findall(r"\d+", n.get("bounds", ""))))
                if len(bounds) == 4 and bounds[2] > bounds[0] and bounds[3] > bounds[1]:
                    return bounds
        time.sleep(1)
    shot(name + "-missing")
    raise AssertionError("Missing UI element " + repr(labels) + " in " + name)

def tap(labels, name, package=None, seconds=30):
    x1, y1, x2, y2 = wait_node(labels, name, package, seconds)
    adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))
    time.sleep(1)

def prefs(name):
    raw = adb("shell", "run-as", PACKAGE, "cat", PREF, check=False)
    (OUT / (name + ".xml")).write_bytes(raw)
    if not raw.strip():
        return {}
    return {n.attrib["name"]: n.get("value", n.text) for n in ET.fromstring(raw)}

def active_values(data):
    return {k: v for k, v in data.items() if k.startswith("active_")}

def fixture():
    # Distinct red/orange, green, blue bands let reviewers distinguish left/right.
    width, height = 1200, 600
    rows = []
    for y in range(height):
        row = bytearray([0])
        for x in range(width):
            band = min(2, x // 400)
            base = [(210, 73, 44), (50, 153, 102), (42, 112, 205)][band]
            delta = 25 * y // height
            row.extend(min(255, c + delta) for c in base)
        rows.append(row)
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(b"".join(rows))) + chunk(b"IEND", b"")
    path = OUT / "tuzion-wide.png"
    path.write_bytes(png)
    adb("shell", "mkdir", "-p", "/sdcard/Download")
    adb("push", str(path), "/sdcard/Download/tuzion-wide.png")
    adb("shell", "am", "broadcast", "-a", "android.intent.action.MEDIA_SCANNER_SCAN_FILE",
        "-d", "file:///sdcard/Download/tuzion-wide.png")
    time.sleep(2)

fixture()
adb("shell", "cmd", "uimode", "night", "no")
adb("shell", "wm", "size", "720x1600")
adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
tap(["Import photo or video"], "import-button", PACKAGE)
shot("file-picker")
# Recent may already list our scanned fixture. Otherwise navigate to Downloads.
try:
    tap(["tuzion-wide.png"], "recent-file", seconds=8)
except AssertionError:
    tap(["Show roots", "Open navigation drawer", "Show navigation drawer", "Open from"], "picker-roots")
    tap(["Downloads"], "picker-downloads")
    tap(["tuzion-wide.png"], "picker-file")
wait_node(["tuzion-wide.png"], "populated-library", PACKAGE)
wait_node(["Start"], "left-frame", PACKAGE)
wait_node(["End"], "right-frame", PACKAGE)
tap(["Full scroll"], "full-scroll", PACKAGE)
wait_node(["Set wallpaper"], "apply-visible", PACKAGE)
data = prefs("draft-full-scroll")
assert float(data["draft_start_x"]) == 0 and float(data["draft_end_x"]) == 1, data
prior = active_values(data)
shot("framing-light")
adb("shell", "cmd", "uimode", "night", "yes")
wait_node(["Start"], "dark-framing", PACKAGE)
shot("framing-dark")
adb("shell", "cmd", "uimode", "night", "no")
wait_node(["Set wallpaper"], "before-cancel", PACKAGE)
tap(["Set wallpaper"], "open-preview-for-cancel", PACKAGE)
# System preview should present its own confirmation UI, not our Compose button.
time.sleep(4)
shot("imported-wallpaper-preview")
dump("imported-wallpaper-preview")
adb("shell", "input", "keyevent", "4")
wait_node(["Start"], "returned-after-cancel", PACKAGE)
assert active_values(prefs("after-cancel")) == prior, "Cancel changed active selection"
tap(["Set wallpaper"], "open-preview-for-apply", PACKAGE)
time.sleep(4)
shot("confirm-system-preview")
doc = dump("confirm-system-preview")
system_package = next((n.get("package") for n in doc.iter("node")
                       if n.get("text", "").casefold() == "set wallpaper" and n.get("package") != PACKAGE), None)
assert system_package, "System confirmation button not found"
tap(["Set wallpaper"], "system-set-wallpaper", system_package)
# A separate destination dialog is optional, depending on system picker version.
try:
    tap(["Home screen", "Home screen and lock screen", "Home and lock screens"], "system-destination", seconds=12)
except AssertionError:
    pass
time.sleep(3)
adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
wait_node(["Start"], "after-system-apply", PACKAGE)
after = prefs("after-system-apply")
assert after.get("active_uri") == after.get("draft_uri"), after
assert float(after["active_start_x"]) == 0 and float(after["active_end_x"]) == 1, after
shot("framing-applied")
(OUT / "wallpaper-after-apply.txt").write_bytes(adb("shell", "dumpsys", "wallpaper"))
adb("shell", "input", "keyevent", "KEYCODE_HOME")
time.sleep(3)
shot("home-wallpaper-applied")
adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.MainActivity")
wait_node(["Start"], "reopen-after-apply", PACKAGE)
# Verify applying again when installed is direct, with no extra system preview.
tap(["Set wallpaper"], "direct-apply", PACKAGE)
wait_node(["Start"], "direct-apply-returned", PACKAGE)
assert active_values(prefs("after-direct-apply")) == active_values(after)
shot("direct-apply")
tap(["Settings"], "open-settings", PACKAGE)
wait_node(["Appearance"], "settings-controls", PACKAGE)
settings = dump("settings-controls")
assert not any(n.get("text") == "Local by design" for n in settings.iter("node"))
shot("settings-light")
adb("shell", "cmd", "uimode", "night", "yes")
wait_node(["Appearance"], "settings-dark-controls", PACKAGE)
shot("settings-dark")
print("Phone framing, cancellation and application UI regression passed.")
