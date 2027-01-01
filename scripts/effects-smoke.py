"""Real user-interface regression on the integrated GLES implementation.
Run existing SAF/import/apply/cancel regression first; no preference injection.
"""
import runpy
import time
import subprocess
import re

h = runpy.run_path("scripts/phone-framing-smoke.py")
adb, shot, dump, wait_node, tap, prefs, active_values = (
    h[k] for k in ("adb", "shot", "dump", "wait_node", "tap", "prefs", "active_values"))
OUT, PACKAGE = h["OUT"], h["PACKAGE"]

def scroll_find(label, name, attempts=8, direction=1):
    for i in range(attempts):
        doc = dump(name)
        for n in doc.iter("node"):
            if n.get("package") != PACKAGE:
                continue
            if label.casefold() in (n.get("text", "").casefold(), n.get("content-desc", "").casefold()):
                b = list(map(int, re.findall(r"\d+", n.get("bounds", ""))))
                if len(b) == 4 and b[2]-b[0] > 0 and b[3]-b[1] > 10:
                    return b
        y1, y2 = (1050, 640) if direction > 0 else (640, 1050)
        adb("shell", "input", "swipe", "320", str(y1), "320", str(y2), "350")
        time.sleep(.6)
    shot(name + "-missing")
    raise AssertionError("Missing scrollable control: " + label)

def click(b):
    adb("shell", "input", "tap", str((b[0]+b[2])//2), str((b[1]+b[3])//2))
    time.sleep(.8)

def slider(label, fraction, name):
    b = scroll_find(label, name)
    x = round(b[0]+(b[2]-b[0]) * fraction)
    adb("shell", "input", "tap", str(x), str((b[1]+b[3])//2))
    time.sleep(1)

def pixels(name, b):
    x0,y0,x1,y1 = b
    # Trim edge radius and letterboxing; inspect actual rendered pixels, not whole UI.
    dx=max(2,(x1-x0)//8); dy=max(2,(y1-y0)//8)
    w=x1-x0-2*dx; h=y1-y0-2*dy
    assert w>10 and h>10, b
    return subprocess.check_output(["convert",str(OUT/(name+".png")),
        "-crop",f"{w}x{h}+{x0+dx}+{y0+dy}","+repage","-depth","8","rgb:-"])

def mean(data):
    return sum(data)/len(data)

def delta(a,b):
    assert len(a)==len(b) and len(a)>0
    return sum(abs(x-y)>6 for x,y in zip(a,b))

def preview_bounds(name):
    return wait_node(["Live effect preview"],name,PACKAGE,seconds=25)

adb("shell","cmd","uimode","night","no")
tap(["Library"], "effects-library", PACKAGE)
baseline = active_values(prefs("effects-active-before"))
click(scroll_find("Edit effects","open-effects"))
# Scroll sufficiently to expose the whole card and the slider below it.
slider_b=scroll_find("Exposure","exposure-control")
b=preview_bounds("gpu-identity")
time.sleep(1)
shot("effects-identity")
identity=pixels("effects-identity",b)
assert mean(identity)>25,"Unrendered/black preview"
slider("Exposure",.88,"exposure-positive")
b2=preview_bounds("gpu-exposure")
time.sleep(1)
shot("effects-exposure")
bright=pixels("effects-exposure",b2)
assert mean(bright)>mean(identity)+12, (mean(identity),mean(bright))
draft=prefs("effects-draft-exposure")
assert float(draft["draft_fx_exposure"])>.5,draft
assert active_values(draft)==baseline,"Draft effect changed active wallpaper"
tap(["Set wallpaper"],"apply-exposure",PACKAGE)
time.sleep(2)
assert float(prefs("effects-active-exposure")["active_fx_exposure"])>.5
adb("shell","input","keyevent","KEYCODE_HOME")
time.sleep(3)
shot("effects-home-exposure")
# Same launcher, same crop, stable upper-middle region away from app icons.
home_region=(120,330,600,850)
base_home=pixels("home-wallpaper-applied",home_region)
bright_home=pixels("effects-home-exposure",home_region)
assert mean(bright_home)>mean(base_home)+8,(mean(base_home),mean(bright_home))
adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
time.sleep(2)
# Activity recreation may collapse the editor. Reopen only if needed.
# Start from top after returning from home, then find the real editor header.
adb("shell","input","swipe","320","400","320","1200","250")
time.sleep(.6)
for _ in range(8):
    doc=dump("return-effects")
    labels={n.get("text") for n in doc.iter("node") if n.get("package")==PACKAGE}
    if "Close effects" in labels:
        break
    if "Edit effects" in labels:
        click(scroll_find("Edit effects","reopen-effects",attempts=1))
        break
    if "Dust" in labels:
        break
    adb("shell","input","swipe","320","1050","320","640","350")
    time.sleep(.6)
else:
    raise AssertionError("Effect editor did not reopen")
click(scroll_find("Dust","select-dust"))
slider("Particle count",.85,"dust-count")
shot("effects-dust-count-selected")
count_prefs=prefs("effects-draft-dust")
assert int(count_prefs["draft_fx_dust_count"])>150, count_prefs
click(scroll_find("Parameter: Particle count","dust-parameter"))
tap(["Particle radius"],"dust-radius-option",PACKAGE)
slider("Particle radius",.85,"dust-radius")
radius_prefs=prefs("effects-draft-radius")
assert float(radius_prefs["draft_fx_dust_radius"])>=9, radius_prefs
click(scroll_find("Parameter: Particle radius","dust-parameter-radius"))
tap(["Particle opacity"],"dust-opacity-option",PACKAGE)
slider("Particle opacity",.85,"dust-opacity")
opacity_prefs=prefs("effects-draft-opacity")
assert float(opacity_prefs["draft_fx_dust_opacity"])>.7, opacity_prefs
b=preview_bounds("gpu-dust")
shot("effects-dust-a")
time.sleep(1.1)
shot("effects-dust-b")
a=pixels("effects-dust-a",b); d=pixels("effects-dust-b",b)
assert delta(a,d)>20,"No changing pixels in live dust preview"
tap(["Set wallpaper"],"apply-dust",PACKAGE)
time.sleep(2)
assert int(prefs("effects-active-dust")["active_fx_dust_count"])>150
adb("shell","input","keyevent","KEYCODE_HOME")
time.sleep(3)
shot("effects-home-dust-a")
time.sleep(1.2)
shot("effects-home-dust-b")
a=pixels("effects-home-dust-a",home_region); d=pixels("effects-home-dust-b",home_region)
assert delta(a,d)>100,"No changing pixels in live wallpaper"
# Motion alone can pass even when a driver draws malformed, elongated particle quads.
# Compare the same launcher crop against its exposure-only reference, away from system UI.
def dust_shapes(name):
    region=(0,300,720,1250)
    reference=pixels("effects-home-exposure",region)
    frame=pixels(name,region)
    w=region[2]-region[0]-2*max(2,(region[2]-region[0])//8)
    h=region[3]-region[1]-2*max(2,(region[3]-region[1])//8)
    assert len(frame)==len(reference)==w*h*3
    # Warm dust increases blue on this orange fixture. Count connected bright components.
    mask=bytearray(frame[i]-reference[i]>12 for i in range(2,len(frame),3))
    compact=0
    oversized=0
    for i in range(w*h):
        if not mask[i]:
            continue
        mask[i]=0
        stack=[i]
        x0=x1=i%w
        y0=y1=i//w
        area=0
        while stack:
            p=stack.pop()
            x,y=p%w,p//w
            area+=1
            x0,x1=min(x0,x),max(x1,x)
            y0,y1=min(y0,y),max(y1,y)
            for nx,ny in ((x-1,y),(x+1,y),(x,y-1),(x,y+1)):
                if 0<=nx<w and 0<=ny<h and mask[ny*w+nx]:
                    q=ny*w+nx
                    mask[q]=0
                    stack.append(q)
        if area<5:
            continue
        bw,bh=x1-x0+1,y1-y0+1
        if max(bw,bh)<=32 and max(bw,bh)<=2.5*min(bw,bh):
            compact+=1
        if max(bw,bh)>45:
            oversized+=1
    print("Particle shape evidence",name,"compact",compact,"oversized",oversized)
    assert compact>=15 and oversized<=2,(name,compact,oversized)

dust_shapes("effects-home-dust-a")
dust_shapes("effects-home-dust-b")
adb("shell","input","keyevent","KEYCODE_SLEEP")
time.sleep(2)
adb("shell","input","keyevent","KEYCODE_WAKEUP")
adb("shell","input","keyevent","82")
time.sleep(3)
shot("effects-home-resumed")
adb("shell","am","start","-W","-n",PACKAGE+"/.MainActivity")
time.sleep(2)
shot("effects-editor-resumed")
(OUT/"effects-logcat.txt").write_bytes(adb("logcat","-d","-s","TuzionWallpaper","TuzionPhotoPreview"))
print("Integrated real GLES preview, draft/active exposure and animated dust pixel regression passed.")
