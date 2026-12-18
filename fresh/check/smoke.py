"""Disposable CI emulator only. Exercise real draws and cache survival."""
import glob
import re
import subprocess
import time
import xml.etree.ElementTree as ET

PACKAGE = "lab.preview.micam"

def adb(*args):
    return subprocess.check_output(["adb", *map(str,args)], text=True, timeout=30)

def start():
    adb("shell","am","start","-W","-n",PACKAGE+"/lab.preview.Lab")

def screen():
    adb("shell","uiautomator","dump","/data/local/tmp/preview.xml")
    return ET.fromstring(adb("exec-out","cat","/data/local/tmp/preview.xml").strip())

def await_node(text):
    end=time.monotonic()+45
    while time.monotonic()<end:
        root=screen()
        for node in root.iter("node"):
            if text in node.get("text",""):
                return node
        time.sleep(0.5)
    raise RuntimeError("Missing UI state "+text)

def press(label):
    node=await_node(label)
    x,y,a,b=map(int,re.findall(r'[0-9]+',node.get('bounds')))
    adb("shell","input","tap",(x+a)//2,(y+b)//2)

adb("install","-r",glob.glob("fresh/build/outputs/apk/debug/*.apk")[0])
start()
press("Run phone tests")
result=await_node("Synthetic phone grid").get("text")
for expected in ("Day · disk","Hour · disk","Hour · memory","Hour · disk again","nine replies","Scroll"):
    assert expected in result,expected
print(result,flush=True)
adb("shell","am","force-stop",PACKAGE)
start()
print(await_node("disk decode 60/60").get("text"),flush=True)
print("PASS synthetic grid, frame milestones and restart")

# Exercise the real local document picker, decoder, two-corner grid and estimator.
adb("shell","wm","size","1080x2240")
adb("shell","wm","density","240")
adb("shell","am","force-stop",PACKAGE)
adb("push","fresh/check/tiles.mp4","/sdcard/Download/tiles.mp4")
adb("shell","am","broadcast","-a","android.intent.action.MEDIA_SCANNER_SCAN_FILE","-d","file:///sdcard/Download/tiles.mp4")
start()
press("Choose a recording")

def bounds(node):
    return list(map(int,re.findall(r'[0-9]+',node.get("bounds"))))

def find_tile():
    for attempt in range(8):
        root=screen()
        nodes=list(root.iter("node"))
        for n in nodes:
            if "tiles" in (n.get("text","")+" "+n.get("content-desc","")).lower():
                left,top,right,bottom=bounds(n)
                adb("shell","input","tap",(left+right)//2,(top+bottom)//2)
                return
        if attempt in (2,4):
            for n in nodes:
                if n.get("content-desc","")=="Show roots" or n.get("text","")=="Downloads":
                    left,top,right,bottom=bounds(n)
                    adb("shell","input","tap",(left+right)//2,(top+bottom)//2)
                    break
    raise AssertionError("Local fixture missing in document picker")
find_tile()
await_node("Tap the centers")
target=next(n for n in screen().iter("node") if n.get("content-desc","").startswith("Final frame"))
l,t,r,b=bounds(target)
for q in (1,5):
    adb("shell","input","tap",l+(r-l)*q//6,t+(b-t)*q//6)
press("Mark grid from two corners")
await_node("9 selected")
press("Analyze selected tiles")
observed=await_node("Stable changes").get("text")
print(observed,flush=True)
assert "Stable changes 9/9" in observed
samples=list(map(int,re.search(r'Tile order .*?\[(.*?)\]',observed).group(1).split(", ")))
assert len(samples)==9 and all(abs(ms-(i+4)*100)<=100 for i,ms in enumerate(samples))
print("PASS chooser, grid calibration and all nine known visual changes")
