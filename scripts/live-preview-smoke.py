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

# Dedicated regression for 1005 phone report. Real SAF and UI strokes,
# actual screen pixel changes (not renderer status alone), pause/resume,
# activity background/foreground, and draft isolation. No pinch helper.
fixture()
adb("shell","cmd","uimode","night","no")
adb("shell","wm","size","720x1600")
adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
tap(["Import photo or video"],"live-import",PACKAGE)
try:
    tap(["regional-portrait.png"],"live-recent",seconds=8)
except AssertionError:
    tap(["Show roots","Open navigation drawer","Show navigation drawer","Open from"],"live-roots")
    tap(["Downloads"],"live-downloads")
    tap(["regional-portrait.png"],"live-file")
wait_node(["regional-portrait.png"],"live-editor",PACKAGE)
gpu("live-source")
prior=active_values(prefs("live-prior"))
shot("live-source")
tool("Motion","live-motion")
tap(["Add motion"],"live-add-motion",PACKAGE)
hide_tools("live-hide-motion")
for index,y in enumerate((.26,.29,.32,.40,.43)):
    token=paint(.24,y,.68,y,"live-paint-"+str(index))
b=frames("live-motion")
roi=uv_box(b,.20,.22,.72,.36)
far=uv_box(b,.08,.51,.91,.57)
m=differences("live-motion-a","live-motion-b",roi)
f=differences("live-motion-a","live-motion-b",far)
print("Live editor motion/far",m,f)
assert m>100 and f==0,(m,f)

# Exercise production zoom control (same saved camera as pinch), not a test
# preference or synthetic renderer status. Test while the editor is playing.
fit_box=b
workspace=viewport()
def centered_zoom_roi(source, workspace, scale, x0,y0,x1,y1):
    sw=(source[2]-source[0])*scale
    sh=(source[3]-source[1])*scale
    left=(workspace[0]+workspace[2]-sw)/2
    top=(workspace[1]+workspace[3]-sh)/2
    return (max(workspace[0],round(left+x0*sw)),
            max(workspace[1],round(top+y0*sh)),
            min(workspace[2],round(left+x1*sw)),
            min(workspace[3],round(top+y1*sh)))
for z in (2,4,8):
    tap(["Change zoom"],"live-zoom-"+str(z),PACKAGE)
    gpu("live-zoom-render-"+str(z))
    # At 8x the visible center of the photo begins near .4375; use the
    # 2x and 4x tests for the upper painted region, then return to 1x.
    if z==8:
        shot("live-zoom-8")
        continue
    time.sleep(.42)
    shot("live-zoom-"+str(z)+"-a")
    time.sleep(.73)
    shot("live-zoom-"+str(z)+"-b")
    close_roi=centered_zoom_roi(fit_box,workspace,z,.35,.39,.65,.45)
    close_far=centered_zoom_roi(fit_box,workspace,z,.40,.50,.60,.55)
    moving=differences("live-zoom-"+str(z)+"-a","live-zoom-"+str(z)+"-b",close_roi)
    still=differences("live-zoom-"+str(z)+"-a","live-zoom-"+str(z)+"-b",close_far)
    print("Zoom motion/far",z,moving,still)
    assert moving>100 and still==0,(z,moving,still)
    assert differences("live-motion-a","live-zoom-"+str(z)+"-a",close_roi)>100,"Zoom did not change visible photo"
    if z==4:
        tap(["Pause"],"live-zoom-pause",PACKAGE)
        gpu("live-zoom-paused")
        time.sleep(.5)
        shot("live-zoom-paused-a")
        time.sleep(.8)
        shot("live-zoom-paused-b")
        assert differences("live-zoom-paused-a","live-zoom-paused-b",close_roi)==0
        tap(["Play"],"live-zoom-play",PACKAGE)
        gpu("live-zoom-resumed")
        shot("live-zoom-resumed-a")
        time.sleep(.73)
        shot("live-zoom-resumed-b")
        assert differences("live-zoom-resumed-a","live-zoom-resumed-b",close_roi)>100
tap(["Change zoom"],"live-zoom-reset",PACKAGE)
b=gpu("live-zoom-fit")
tap(["Pause"],"live-pause",PACKAGE)
b=gpu("live-paused")
time.sleep(.5)
shot("live-paused-a")
time.sleep(.8)
shot("live-paused-b")
assert differences("live-paused-a","live-paused-b",roi)==0,"Pause did not freeze actual pixels"
tap(["Play"],"live-play",PACKAGE)
b=frames("live-resume")
assert differences("live-resume-a","live-resume-b",roi)>100
tool("Particles","live-particles")
tap(["Add emitter"],"live-add-emitter",PACKAGE)
hide_tools("live-hide-emitter")
token=paint(.30,.64,.49,.64,"live-emitter-painted")
b=frames("live-combined")
roi=uv_box(b,.20,.22,.72,.36)
dust=uv_box(b,.22,.58,.89,.75)
far=uv_box(b,.08,.05,.92,.14)
m=differences("live-combined-a","live-combined-b",roi)
e=differences("live-combined-a","live-combined-b",dust)
f=differences("live-combined-a","live-combined-b",far)
print("Live editor combined motion/emitter/far",m,e,f)
assert m>100 and e>20 and f==0,(m,e,f)
adb("shell","input","keyevent","KEYCODE_HOME")
time.sleep(3)
adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
b=frames("live-after-background")
m=differences("live-after-background-a","live-after-background-b",roi)
e=differences("live-after-background-a","live-after-background-b",dust)
f=differences("live-after-background-a","live-after-background-b",far)
print("After background motion/emitter/far",m,e,f)
assert m>100 and e>20 and f==0,(m,e,f)
assert differences("live-combined-a","live-after-background-a",far)==0,"Static exterior changed or black on resume"
after=prefs("live-after-background-prefs")
assert after.get("draft_region_snapshot")==token and active_values(after)==prior
print("Actual live editor zoom 2x/4x motion, emitter, pause/resume and background recovery PASS")


# Critical Wave 6A integration: exercise every new production style with
# the SAME painted mask. Keep the original preview regression above unchanged.
# Read preferences for snapshot tokens only, never modify the app state.
if "--catalog" in __import__("sys").argv:
    def select_style(tool_name, previous, style, name):
        before=prefs(name+"-before").get("draft_region_snapshot")
        tool(tool_name,name+"-panel")
        tap(["Effect: "+previous],name+"-picker",PACKAGE)
        tap([style],name+"-select",PACKAGE)
        token=wait_pref_change(before,name+"-persist")
        wait_node(["Effect: "+style],name+"-selected",PACKAGE)
        shot(name+"-controls")
        hide_tools(name+"-hide")
        return token

    # Existing wind and dust already passed actual fit, zoom, pause and
    # background checks. The motion mask is retained through all style changes.
    previous="Wind"
    for kind in ("Breathing","Sway","Water ripple","Breathing"):
        name="catalog-"+kind.lower().replace(" ","-")+("-final" if kind=="Breathing" and previous=="Water ripple" else "")
        token=select_style("Motion",previous,kind,name)
        b=frames(name)
        roi=uv_box(b,.20,.22,.72,.46)
        far=uv_box(b,.08,.05,.92,.14)
        m=differences(name+"-a",name+"-b",roi)
        f=differences(name+"-a",name+"-b",far)
        print("Catalog motion",kind,m,f,flush=True)
        assert m>100 and f==0,(kind,m,f)
        previous=kind

    # Source-centered 2x view of the breathing mask, without resetting playback.
    fit_box=b
    workspace=viewport()
    tap(["Change zoom"],"catalog-breath-zoom",PACKAGE)
    gpu("catalog-breath-zoom-gpu")
    shot("catalog-breath-zoom-a")
    time.sleep(.91)
    shot("catalog-breath-zoom-b")
    close_roi=centered_zoom_roi(fit_box,workspace,2,.28,.39,.70,.45)
    assert differences("catalog-breath-zoom-a","catalog-breath-zoom-b",close_roi)>100
    tap(["Pause"],"catalog-breath-pause",PACKAGE)
    gpu("catalog-breath-paused")
    time.sleep(.5)
    shot("catalog-breath-paused-a")
    time.sleep(.8)
    shot("catalog-breath-paused-b")
    assert differences("catalog-breath-paused-a","catalog-breath-paused-b",close_roi)==0
    tap(["Play"],"catalog-breath-resume",PACKAGE)
    tap(["Fit"],"catalog-fit-reset",PACKAGE)
    gpu("catalog-fit-gpu")

    previous="Dust"
    for kind in ("Pollen","Fireflies","Rain","Snow"):
        name="catalog-"+kind.lower()
        token=select_style("Particles",previous,kind,name)
        b=frames(name)
        # Below the textured motion band, so moving pixels must be particles.
        dust=uv_box(b,.06,.49,.96,.98)
        far=uv_box(b,.08,.05,.92,.14)
        e=differences(name+"-a",name+"-b",dust)
        f=differences(name+"-a",name+"-b",far)
        print("Catalog particle",kind,e,f,flush=True)
        assert e>20 and f==0,(kind,e,f)
        previous=kind
    # Actual chooser cancel and confirm, and persisted snapshot restored from library.
    before=prefs("catalog-before-apply")
    assert before.get("draft_region_snapshot")==token and active_values(before)==prior
    tap(["Set wallpaper"],"catalog-cancel-open",PACKAGE)
    time.sleep(4)
    shot("catalog-system-cancel")
    adb("shell","input","keyevent","4")
    wait_node(["Set wallpaper"],"catalog-after-cancel",PACKAGE)
    assert active_values(prefs("catalog-cancel-values"))==prior
    tap(["Set wallpaper"],"catalog-apply-open",PACKAGE)
    time.sleep(4)
    shot("catalog-system-apply")
    doc=dump("catalog-system-apply")
    system_package=next((n.get("package") for n in doc.iter("node")
        if n.get("text","").casefold()=="set wallpaper" and n.get("package")!=PACKAGE),None)
    assert system_package,"System confirmation required"
    tap(["Set wallpaper"],"catalog-system-confirm",system_package)
    try:
        tap(["Home screen","Home screen and lock screen","Home and lock screens"],"catalog-destination",seconds=12)
    except AssertionError:
        pass
    time.sleep(3)
    adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
    wait_node(["Set wallpaper"],"catalog-installed",PACKAGE)
    after=prefs("catalog-active")
    assert after.get("active_region_snapshot")==token and after["active_uri"]==after["draft_uri"],after
    adb("shell","input","keyevent","KEYCODE_HOME")
    time.sleep(3)
    shot("catalog-home-a")
    time.sleep(.87)
    shot("catalog-home-b")
    m=differences("catalog-home-a","catalog-home-b",(150,368,570,720))
    e=differences("catalog-home-a","catalog-home-b",(100,840,650,1440))
    print("Installed catalog breath/snow pixels",m,e,flush=True)
    assert m>100 and e>20,(m,e)
    adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
    wait_node(["Set wallpaper"],"catalog-reopen",PACKAGE)
    tap(["Back"],"catalog-back-library",PACKAGE)
    tap(["regional-portrait.png"],"catalog-reopen-item",PACKAGE)
    wait_node(["Set wallpaper"],"catalog-restored",PACKAGE)
    assert prefs("catalog-restored-values")["draft_region_snapshot"]==token
    tool("Motion","catalog-restored-motion")
    wait_node(["Effect: Breathing"],"catalog-restored-breath",PACKAGE)
    hide_tools("catalog-restored-motion-hide")
    tool("Particles","catalog-restored-particles")
    wait_node(["Effect: Snow"],"catalog-restored-snow",PACKAGE)
    hide_tools("catalog-restored-particles-hide")
    b=frames("catalog-restored-combined")
    assert differences("catalog-restored-combined-a","catalog-restored-combined-b",uv_box(b,.20,.22,.72,.46))>100
    assert differences("catalog-restored-combined-a","catalog-restored-combined-b",uv_box(b,.06,.49,.96,.98))>20
    print("Wave 6A catalog UI, real animation, zoom, apply/cancel and restore PASS",flush=True)
