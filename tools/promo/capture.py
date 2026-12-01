"""Capture authentic UI from an explicitly selected Android device."""
from pathlib import Path
import argparse, subprocess, re, time, xml.etree.ElementTree as ET, sys
sys.stdout.reconfigure(encoding='utf-8')

ROOT = Path(__file__).resolve().parents[2]
OUT = ROOT / 'build/promo-20261201/screens'
ADB = Path('C:/Users/KNONO/AppData/Local/Android/Sdk/platform-tools/adb.exe')

def adb(*args):
    return subprocess.check_output([str(ADB), '-s', 'emulator-5554', *map(str,args)])

def ui():
    for attempt in range(4):
        try:
            adb('shell','rm','-f','/sdcard/spektramat-promo.xml')
            adb('shell','uiautomator','dump','/sdcard/spektramat-promo.xml')
            data=adb('shell','cat','/sdcard/spektramat-promo.xml')
            if data.startswith(b'<?xml'): return ET.fromstring(data)
        except subprocess.CalledProcessError:
            pass
        time.sleep(1)
    raise RuntimeError('Could not capture a fresh UI hierarchy')

def tap(label):
    nodes = list(ui().iter('node'))
    for n in nodes:
        if n.get('text') == label or n.get('content-desc') == label:
            x1,y1,x2,y2 = map(int,re.findall(r'\d+',n.get('bounds')))
            adb('shell','input','tap',(x1+x2)//2,(y1+y2)//2)
            time.sleep(1.5)
            return
    raise ValueError('Visible UI label not found: '+label)

def shot(name):
    time.sleep(1.2)
    OUT.mkdir(parents=True,exist_ok=True)
    p = OUT/(name+'.png')
    p.write_bytes(adb('exec-out','screencap','-p'))
    print(p)

if __name__ == '__main__':
    ap=argparse.ArgumentParser();ap.add_argument('action');ap.add_argument('args',nargs='*');a=ap.parse_args()
    if a.action=='ui':
        for n in ui().iter('node'):
            s=n.get('text') or n.get('content-desc')
            if s: print(s,n.get('bounds'))
    elif a.action=='tap':
        for label in a.args: tap(label)
    elif a.action=='shot':shot(a.args[0])
    elif a.action=='xy':adb('shell','input','tap',*a.args)
    elif a.action=='swipe':adb('shell','input','swipe',*a.args)
    elif a.action=='key':adb('shell','input','keyevent',a.args[0])
