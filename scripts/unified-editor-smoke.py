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
b=gpu("regional-source")
assert b[3]-b[1]>=800,(b,"Portrait image should occupy at least half the screen")
shot("regional-full-editor")
assert not any(n.get("text")=="Library" for n in dump("regional-editor-only").iter("node") if n.get("package")==PACKAGE)
assert_no_old_modes()
prior=active_values(prefs("regional-original"))
tool("Color","regional-color")
slider=wait_node(["Exposure"],"regional-exposure-slider",PACKAGE)
assert not any(n.get("text","").startswith("Parameter:") for n in dump("regional-color-panel").iter("node"))
shot("regional-color-panel")
adb("shell","input","tap",str(round(slider[0]+.75*(slider[2]-slider[0]))),str((slider[1]+slider[3])//2))
time.sleep(2)
assert float(prefs("regional-color-edited")["draft_fx_exposure"])>.3
gpu("regional-color-rendered")
shot("regional-color-rendered")
tap(["Reset color"],"regional-color-reset",PACKAGE)
time.sleep(1)
assert float(prefs("regional-color-reset-values")["draft_fx_exposure"])==0
hide_tools("zoom-hide-color")
tap(["Pause"],"zoom-pause",PACKAGE)
b=gpu("zoom-fit")
shot("zoom-original")
pinch(viewport())
gpu("zoom-rendered")
shot("zoom-before-switch")
# Source pattern should actually change on pinch, not just an accessibility flag.
roi=uv_box(b,.30,.30,.70,.42)
assert differences("zoom-original","zoom-before-switch",roi)>100,(b,"Pinch did not change pixels")
tool("Motion","zoom-motion")
hide_tools("zoom-hide-motion")
gpu("zoom-after-tool")
shot("zoom-after-switch")
assert differences("zoom-before-switch","zoom-after-switch",roi)==0,"Tool switch reset zoom/focal point"
assert_no_old_modes()
tap(["Fit"],"zoom-reset-explicit",PACKAGE)
tap(["Play"],"zoom-resume",PACKAGE)
# Two separate motion regions with independent masks, not two strokes in one mask.
tool("Motion","regional-motion")
tap(["Add motion"],"regional-add-motion",PACKAGE)
hide_tools("regional-hide-motion-panel")
t=paint(.24,.27,.64,.27,"regional-motion-painted")
t=paint(.24,.29,.64,.29,"regional-motion-painted-2")
tool("Motion","regional-motion-controls")
tap(["Add motion"],"regional-add-second-motion",PACKAGE)
hide_tools("regional-hide-second-motion")
t=paint(.24,.39,.64,.39,"regional-motion-second")
t=paint(.24,.41,.64,.41,"regional-motion-second-2")
tool("Motion","regional-motion-mask-controls")
mask_off("regional-motion-mask-hide")
hide_tools("regional-motion-controls-hide")
b=frames("regional-motion")
m1=differences("regional-motion-a","regional-motion-b",uv_box(b,.20,.23,.68,.33))
m2=differences("regional-motion-a","regional-motion-b",uv_box(b,.20,.35,.68,.45))
far=differences("regional-motion-a","regional-motion-b",uv_box(b,.13,.53,.87,.60))
print("Two independent local warp pixels",m1,m2,far)
assert m1>100 and m2>100 and far==0,(m1,m2,far)
# Freeze exact frame, then verify a real color edit while paused and continued freeze.
tap(["Pause"],"motion-pause",PACKAGE)
b=gpu("motion-paused")
time.sleep(.5)
shot("paused-a")
time.sleep(.8)
shot("paused-b")
roi=uv_box(b,.20,.23,.68,.45)
assert differences("paused-a","paused-b",roi)==0,"Paused motion advanced"
tool("Color","paused-color")
slider=wait_node(["Exposure"],"paused-exposure",PACKAGE)
adb("shell","input","tap",str(round(slider[0]+.75*(slider[2]-slider[0]))),str((slider[1]+slider[3])//2))
time.sleep(1)
gpu("paused-edit-render")
hide_tools("paused-color-hide")
b=gpu("paused-edit")
shot("paused-edited-a")
time.sleep(.8)
shot("paused-edited-b")
roi=uv_box(b,.20,.23,.68,.45)
assert differences("paused-a","paused-edited-a",roi)>100,"Paused edit did not render"
assert differences("paused-edited-a","paused-edited-b",roi)==0,"Paused edit restarted clock"
tool("Color","paused-color-reset-panel")
tap(["Reset color"],"paused-reset-color",PACKAGE)
hide_tools("paused-reset-hide")
gpu("paused-reset-render")
shot("paused-reset")
assert differences("paused-a","paused-reset",roi)==0,"Reset while paused did not preserve phase"
tap(["Play"],"motion-resume",PACKAGE)
b=frames("motion-resumed")
assert differences("motion-resumed-a","motion-resumed-b",uv_box(b,.20,.23,.68,.33))>100
# Two independently painted emitters. No switching to a separate playback screen.
tool("Particles","regional-particles")
tap(["Add emitter"],"regional-add-emitter",PACKAGE)
hide_tools("regional-hide-emitter")
token=paint(.30,.64,.49,.64,"regional-emitter-painted")
tool("Particles","regional-emitter-controls")
tap(["Add emitter"],"regional-add-second-emitter",PACKAGE)
hide_tools("regional-hide-second-emitter")
token=paint(.30,.78,.49,.78,"regional-emitter-second")
tool("Particles","regional-emitter-mask-controls")
mask_off("regional-emitter-mask-hide")
hide_tools("regional-emitter-controls-hide")
b=frames("regional-combined")
motion=differences("regional-combined-a","regional-combined-b",uv_box(b,.20,.23,.68,.33))
motion2=differences("regional-combined-a","regional-combined-b",uv_box(b,.20,.35,.68,.45))
emission=differences("regional-combined-a","regional-combined-b",uv_box(b,.22,.58,.88,.70))
emission2=differences("regional-combined-a","regional-combined-b",uv_box(b,.22,.73,.88,.85))
far=differences("regional-combined-a","regional-combined-b",uv_box(b,.07,.05,.93,.15))
print("Combined four layer pixels",motion,motion2,emission,emission2,far)
assert motion>100 and motion2>100 and emission>20 and emission2>20 and far==0,(motion,motion2,emission,emission2,far)
assert_no_old_modes()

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
m=differences("regional-home-a","regional-home-b",(150,368,570,520))
m2=differences("regional-home-a","regional-home-b",(150,560,570,720))
e=differences("regional-home-a","regional-home-b",(150,928,640,1120))
e2=differences("regional-home-a","regional-home-b",(150,1168,640,1360))
print("Installed wallpaper four layer pixels",m,m2,e,e2)
assert m>100 and m2>100 and e>20 and e2>20,(m,m2,e,e2)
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
landscape_bounds=gpu("regional-landscape-source")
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
