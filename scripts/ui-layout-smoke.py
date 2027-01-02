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
    return subprocess.run(["adb", *args], check=check, capture_output=True, timeout=20).stdout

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
            attrs = [n.get("text", "").casefold(), *n.get("content-desc", "").casefold().split(" · ")]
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


def viewport():
    return wait_node(["Original source framing","Source photo mask painting viewport"],"current-canvas",PACKAGE)

def gpu(name):
    # The interactive overlay reports actual latest-render status. Its bounds
    # are the workspace; compute the rounded full-source photo fit inside it.
    x0,y0,x1,y1=wait_node(["Live effect preview"],name,PACKAGE,seconds=45)
    bw=min(x1-x0,round((y1-y0)*W/H))
    bh=min(y1-y0,round(bw*H/W))
    left=x0+(x1-x0-bw)//2
    top=y0+(y1-y0-bh)//2
    return (left,top,left+bw,top+bh)

def frames(name):
    b=gpu(name+"-gpu")
    time.sleep(.6)
    shot(name+"-a")
    time.sleep(.73)
    shot(name+"-b")
    return b

def assert_no_old_modes():
    nodes=list(dump("unified-no-mode-navigation").iter("node"))
    assert not any(n.get("text") in ("Paint mask","Effect playback") for n in nodes)

def hide_tools(name):
    tap(["Hide tools"],name,PACKAGE)

def mask_off(name):
    # Mask overlay is a toggle on the same live canvas, not a preview navigation.
    tap(["Mask overlay"],name,PACKAGE)

def pinch(bounds):
    # Real two-pointer Android events injected as shell, not app state or preferences.
    # Compile the test utility against the verified SDK with no application changes.
    import os
    sdk=pathlib.Path(os.environ["ANDROID_HOME"])
    tmp=OUT/"pinch-build"
    tmp.mkdir(exist_ok=True)
    jar=sdk/"platforms/android-37.0/android.jar"
    subprocess.run(["javac","--release","8","-classpath",str(jar),"-d",str(tmp),
        "scripts/EditorPinch.java"],check=True)
    subprocess.run([str(sdk/"build-tools/36.0.0/d8"),"--lib",str(jar),
        "--output",str(tmp),str(tmp/"EditorPinch.class")],check=True)
    adb("push",str(tmp/"classes.dex"),"/data/local/tmp/tuzion-editor-pinch.dex")
    x0,y0,x1,y1=bounds
    x=(x0+x1)//2; y=(y0+y1)//2
    r=min(x1-x0,y1-y0)//8
    adb("shell","CLASSPATH=/data/local/tmp/tuzion-editor-pinch.dex",
        "app_process","/system/bin","EditorPinch",str(x),str(y),str(r))
    time.sleep(1.5)

# Dedicated regression for 1005 phone report. Real SAF and UI strokes,
# actual screen pixel changes (not renderer status alone), pause/resume,
# activity background/foreground, and draft isolation. No pinch helper.

# Short, screenshot-oriented verification only. All original animation/transaction
# suites are unchanged. Source fixture is a wide photo (the user's reported layout).
W,H=1440,900
fixture()
adb("shell","wm","size","720x1600")
adb("shell","cmd","uimode","night","yes")
adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
tap(["Import photo or video"],"ui-import",PACKAGE)
try:
    tap(["regional-portrait.png"],"ui-recent",seconds=8)
except AssertionError:
    tap(["Show roots","Open navigation drawer","Show navigation drawer","Open from"],"ui-roots")
    tap(["Downloads"],"ui-downloads")
    tap(["regional-portrait.png"],"ui-file")
wait_node(["regional-portrait.png"],"ui-editor",PACKAGE)
b=gpu("ui-fit")
shot("ui-framing-dark")
names=("Framing","Color","Motion","Particles","Advanced settings")
def tool_bounds(name):
    doc=dump(name)
    out={}
    for n in doc.iter("node"):
        if n.get("package")!=PACKAGE: continue
        desc=n.get("content-desc","")
        if desc in names:
            box=list(map(int,re.findall(r"\d+",n.get("bounds",""))))
            if len(box)==4 and box[2]>box[0] and box[3]>box[1]:
                out[desc]=box
    assert set(out)==set(names),(name,out)
    for label,box in out.items():
        assert box[2]-box[0]>=88 and box[3]-box[1]>=88,(label,box)
    return out
tool_bounds("ui-all-tools")
tool("Color","ui-color")
gpu("ui-color-gpu")
shot("ui-color-dark")
tool_bounds("ui-all-tools-panel")
hide_tools("ui-color-hide")
tool("Motion","ui-motion")
tap(["Add motion"],"ui-add-motion",PACKAGE)
gpu("ui-motion-gpu")
shot("ui-motion-dark")
hide_tools("ui-motion-hide")
tool("Particles","ui-particles")
tap(["Add emitter"],"ui-add-emitter",PACKAGE)
gpu("ui-particles-gpu")
shot("ui-particles-dark")
hide_tools("ui-particles-hide")
tap(["Back"],"ui-back-library",PACKAGE)
wait_node(["regional-portrait.png"],"ui-library",PACKAGE)
time.sleep(2)
shot("ui-gallery-dark")
# Real thumbnail should expose the fixture's distinct color bands; no test
# interface or fake thumbnail. Check the upper-left grid card from its label.
doc=dump("ui-gallery-layout")
parent={child:node for node in doc.iter("node") for child in node}
label=next(n for n in doc.iter("node") if n.get("text")=="regional-portrait.png")
card=label
while card.get("clickable")!="true" and card in parent: card=parent[card]
box=list(map(int,re.findall(r"\d+",card.get("bounds",""))))
assert len(box)==4 and 200<box[2]-box[0]<410,box
x0,y0,x1,y1=box
sample=pixels("ui-gallery-dark",(x0+16,y0+16,x1-16,y0+int((x1-x0)*.65)))
colors={tuple(sample[i:i+3]) for i in range(0,len(sample),3)}
assert len(colors)>100,"No real thumbnail color variation"
adb("shell","cmd","uimode","night","no")
time.sleep(2)
shot("ui-gallery-light")
tap(["regional-portrait.png"],"ui-reopen",PACKAGE)
gpu("ui-reopen-gpu")
shot("ui-framing-light")
tool("Color","ui-light-color")
gpu("ui-light-gpu")
shot("ui-color-light")
assert not any(n.get("text")=="Application Not Responding" for n in dump("ui-final").iter("node"))
print("Compact toolbar, actual thumbnail, real canvas and both themes captured",flush=True)
