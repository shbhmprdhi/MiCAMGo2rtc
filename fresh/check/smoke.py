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
