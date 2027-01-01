"""UI-only regional editor regression: real SAF, painting, playback, persistence and apply.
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


# Portrait photo with a textured "hair" area and dark emitter background.
# No preference/file injection: only import this source via the Android document picker.
W, H = 900, 1440
def fixture():
    rows=[]
    for y in range(H):
        row=bytearray([0])
        for x in range(W):
            if .15*W < x < .8*W and .18*H < y < .46*H:
                stripe=((x + y//5)//6)%2
                rgb=(190,115,55) if stripe else (35,42,65)
            elif y > .57*H:
                rgb=(28+y//60,39+y//70,58+y//80)
            else:
                rgb=(75+x//25,96+y//35,123+x//50)
            row.extend(rgb)
        rows.append(row)
    def chunk(tag,data):
        return struct.pack(">I",len(data))+tag+data+struct.pack(">I",zlib.crc32(tag+data))
    png=b"\x89PNG\r\n\x1a\n"+chunk(b"IHDR",struct.pack(">IIBBBBB",W,H,8,2,0,0,0))
    png+=chunk(b"IDAT",zlib.compress(b"".join(rows)))+chunk(b"IEND",b"")
    f=OUT/"regional-portrait.png"
    f.write_bytes(png)
    adb("shell","mkdir","-p","/sdcard/Download")
    adb("push",str(f),"/sdcard/Download/regional-portrait.png")
    adb("shell","am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE",
        "-d","file:///sdcard/Download/regional-portrait.png")
    time.sleep(2)

def click(bounds):
    x0,y0,x1,y1=bounds
    adb("shell","input","tap",str((x0+x1)//2),str((y0+y1)//2))
    time.sleep(.8)

def tool(label,name):
    try:
        tap([label],name,PACKAGE,seconds=5)
    except AssertionError:
        b=wait_node(["Framing","Color","Motion","Particles"],name+"-row",PACKAGE)
        y=(b[1]+b[3])//2
        adb("shell","input","swipe","650",str(y),"150",str(y),"300")
        tap([label],name+"-scroll",PACKAGE)

def wait_pref_change(before,name,key="draft_region_snapshot"):
    deadline=time.monotonic()+20
    while time.monotonic()<deadline:
        d=prefs(name)
        if d.get(key) and d[key]!=before:
            time.sleep(.8)
            return d[key]
        time.sleep(.7)
    raise AssertionError("Snapshot did not persist: "+name)

def paint(x0,y0,x1,y1,name):
    b=wait_node(["Source photo mask painting viewport"],name,PACKAGE)
    scale=min((b[2]-b[0])/W,(b[3]-b[1])/H)
    left=(b[0]+b[2]-W*scale)/2
    top=(b[1]+b[3]-H*scale)/2
    coords=[round(left+x0*W*scale),round(top+y0*H*scale),
        round(left+x1*W*scale),round(top+y1*H*scale)]
    before=prefs(name+"-before").get("draft_region_snapshot")
    adb("shell","input","swipe",*(str(v) for v in coords),"650")
    token=wait_pref_change(before,name+"-saved")
    shot(name)
    return token

def pixels(name,box):
    x0,y0,x1,y1=map(int,box)
    assert x1>x0 and y1>y0
    return subprocess.check_output(["convert",str(OUT/(name+".png")),"-crop",
        f"{x1-x0}x{y1-y0}+{x0}+{y0}","+repage","-depth","8","rgb:-"])

def uv_box(b,x0,y0,x1,y1):
    return (round(b[0]+(b[2]-b[0])*x0),round(b[1]+(b[3]-b[1])*y0),
            round(b[0]+(b[2]-b[0])*x1),round(b[1]+(b[3]-b[1])*y1))

def differences(a,b,region):
    p,q=pixels(a,region),pixels(b,region)
    assert len(p)==len(q)>0
    return sum(max(abs(p[i+j]-q[i+j]) for j in range(3))>8 for i in range(0,len(p),3))

def playback_frames(name):
    tap(["Effect playback"],name+"-play",PACKAGE)
    b=wait_node(["Live effect preview"],name+"-gpu",PACKAGE,seconds=40)
    time.sleep(.8)
    shot(name+"-a")
    time.sleep(.73)
    shot(name+"-b")
    return b

fixture()
adb("shell","cmd","uimode","night","no")
adb("shell","wm","size","720x1600")
adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
tap(["Import photo or video"],"regional-import",PACKAGE)
try:
    tap(["regional-portrait.png"],"regional-recent",seconds=8)
except AssertionError:
    tap(["Show roots","Open navigation drawer","Show navigation drawer","Open from"],"regional-roots")
    tap(["Downloads"],"regional-downloads")
    tap(["regional-portrait.png"],"regional-file")
wait_node(["regional-portrait.png"],"regional-editor",PACKAGE)
b=wait_node(["Original source framing"],"regional-source",PACKAGE)
assert b[3]-b[1]>=800,(b,"Portrait image should occupy at least half the screen")
shot("regional-full-editor")
assert not any(n.get("text")=="Library" for n in dump("regional-editor-only").iter("node") if n.get("package")==PACKAGE)
prior=active_values(prefs("regional-original"))
tool("Color","regional-color")
slider=wait_node(["Exposure"],"regional-exposure-slider",PACKAGE)
assert not any(n.get("text","").startswith("Parameter:") for n in dump("regional-color-panel").iter("node"))
shot("regional-color-panel")
adb("shell","input","tap",str(round(slider[0]+.75*(slider[2]-slider[0]))),str((slider[1]+slider[3])//2))
time.sleep(2)
assert float(prefs("regional-color-edited")["draft_fx_exposure"])>.3
wait_node(["Live effect preview"],"regional-color-rendered",PACKAGE)
shot("regional-color-rendered")
tap(["Reset color"],"regional-color-reset",PACKAGE)
time.sleep(1)
assert float(prefs("regional-color-reset-values")["draft_fx_exposure"])==0
tool("Motion","regional-motion")
tap(["Add motion"],"regional-add-motion",PACKAGE)
tap(["Regions"],"regional-hide-layers",PACKAGE)
t=paint(.24,.32,.64,.32,"regional-motion-painted")
# A second adjacent stroke gives the local warp a broad, feathered interior.
t=paint(.24,.35,.64,.35,"regional-motion-painted-2")
b=playback_frames("regional-motion")
inside=uv_box(b,.22,.29,.66,.39)
outside=uv_box(b,.13,.53,.87,.63)
changed=differences("regional-motion-a","regional-motion-b",inside)
unchanged=differences("regional-motion-a","regional-motion-b",outside)
print("Local warp pixel evidence",changed,unchanged)
assert changed>100 and unchanged==0,(changed,unchanged)
tool("Particles","regional-particles")
tap(["Add emitter"],"regional-add-emitter",PACKAGE)
tap(["Regions"],"regional-hide-emitter-layers",PACKAGE)
token=paint(.30,.70,.49,.70,"regional-emitter-painted")
b=playback_frames("regional-combined")
motion=differences("regional-combined-a","regional-combined-b",uv_box(b,.22,.29,.66,.39))
emission=differences("regional-combined-a","regional-combined-b",uv_box(b,.22,.59,.95,.82))
far=differences("regional-combined-a","regional-combined-b",uv_box(b,.07,.05,.93,.15))
print("Combined local motion/emitter/far pixels",motion,emission,far)
assert motion>100 and emission>20 and far==0,(motion,emission,far)
before=prefs("regional-before-apply")
assert before["draft_region_snapshot"]==token and active_values(before)==prior
tap(["Set wallpaper"],"regional-cancel-open",PACKAGE)
time.sleep(4)
shot("regional-system-preview-cancel")
adb("shell","input","keyevent","4")
wait_node(["Set wallpaper"],"regional-after-cancel",PACKAGE)
assert active_values(prefs("regional-cancel-values"))==prior
tap(["Set wallpaper"],"regional-apply-open",PACKAGE)
time.sleep(4)
shot("regional-system-preview-apply")
doc=dump("regional-system-preview-apply")
system_package=next((n.get("package") for n in doc.iter("node")
    if n.get("text","").casefold()=="set wallpaper" and n.get("package")!=PACKAGE),None)
assert system_package,"System confirmation required"
tap(["Set wallpaper"],"regional-system-confirm",system_package)
try:
    tap(["Home screen","Home screen and lock screen","Home and lock screens"],"regional-destination",seconds=12)
except AssertionError:
    pass
time.sleep(3)
adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
wait_node(["Set wallpaper"],"regional-installed",PACKAGE)
after=prefs("regional-active")
assert after.get("active_region_snapshot")==token and after["active_uri"]==after["draft_uri"],after
adb("shell","input","keyevent","KEYCODE_HOME")
time.sleep(3)
shot("regional-home-a")
time.sleep(.87)
shot("regional-home-b")
# Launcher UI stays still across the capture; compare distinct middle photo regions.
m=differences("regional-home-a","regional-home-b",(150,450,570,650))
e=differences("regional-home-a","regional-home-b",(150,960,640,1260))
print("Installed wallpaper motion/emitter pixels",m,e)
assert m>100 and e>20,(m,e)
adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
wait_node(["Set wallpaper"],"regional-reopen",PACKAGE)
tap(["Back"],"regional-back-library",PACKAGE)
tap(["regional-portrait.png"],"regional-reopen-item",PACKAGE)
wait_node(["Set wallpaper"],"regional-restored",PACKAGE)
assert prefs("regional-reopen-values")["draft_region_snapshot"]==token
shot("regional-reopened")
# Existing installed wallpaper must accept direct apply without another chooser.
tap(["Set wallpaper"],"regional-direct-apply",PACKAGE)
wait_node(["Set wallpaper"],"regional-direct-return",PACKAGE)
assert prefs("regional-direct-values")["active_region_snapshot"]==token
adb("shell","settings","put","system","accelerometer_rotation","0")
adb("shell","settings","put","system","user_rotation","1")
time.sleep(3)
landscape_bounds=wait_node(["Original source framing"],"regional-landscape-source",PACKAGE)
assert landscape_bounds[3]-landscape_bounds[1]>=360,(landscape_bounds,"Landscape photo height regressed")
shot("regional-landscape")
adb("shell","settings","put","system","user_rotation","0")
time.sleep(2)
adb("shell","cmd","uimode","night","yes")
time.sleep(3)
shot("regional-dark")
adb("shell","cmd","uimode","night","no")
adb("shell","input","keyevent","KEYCODE_HOME")
adb("shell","input","keyevent","KEYCODE_SLEEP")
time.sleep(2)
adb("shell","input","keyevent","KEYCODE_WAKEUP")
adb("shell","input","keyevent","82")
time.sleep(3)
shot("regional-home-resume")
print("Real regional editor, local warp, local emitter, active/cancel and restore regression passed.")
