"""Inspect real encoded files, not just renderer inputs."""
from pathlib import Path
import hashlib,json,re,subprocess
import cv2,numpy as np,imageio_ffmpeg
from PIL import Image,ImageDraw
ROOT=Path(__file__).resolve().parents[2];A=ROOT/'docs/media/v0.1.0';B=ROOT/'build/promo-20261201'
report={'videos':[],'characters':[],'assets':[],'links':{}}
for name,size in [('spektramat-v010-landscape.mp4',(1920,1080)),('spektramat-v010-portrait.mp4',(1080,1920))]:
    p=A/name;cap=cv2.VideoCapture(str(p));fps=cap.get(cv2.CAP_PROP_FPS);count=0;dark=[];stills=[]
    while True:
        ok,im=cap.read()
        if not ok:break
        if float(np.mean(im))<1:dark.append(count)
        if count in [24,84,175,223,288,384,446,511,552,600,672]:stills.append((count,Image.fromarray(cv2.cvtColor(im,cv2.COLOR_BGR2RGB))))
        count+=1
    cap.release()
    assert count==720,(name,count)
    assert fps==24,(name,fps)
    assert stills[0][1].size==size
    ff=imageio_ffmpeg.get_ffmpeg_exe()
    decoded=subprocess.run([ff,'-v','error','-i',str(p),'-f','null','-'],capture_output=True,text=True)
    probe=subprocess.run([ff,'-hide_banner','-i',str(p)],capture_output=True,text=True).stderr
    assert decoded.returncode==0 and not decoded.stderr,decoded.stderr
    assert 'Audio: aac' in probe,probe
    dur=re.search(r'Duration: ([\d:.]+)',probe).group(1)
    assert dur=='00:00:30.00',dur
    assert not dark,dark
    report['videos'].append(dict(file=name,width=size[0],height=size[1],fps=fps,frames=count,duration=dur,audio='AAC stereo 48000 Hz',fullDecode='passed',blackFrameCount=len(dark),bytes=p.stat().st_size,sha256=hashlib.sha256(p.read_bytes()).hexdigest()))
    thumb=(288,512) if size[0]<size[1] else (512,288);sheet=Image.new('RGB',(thumb[0]*3,(thumb[1]+30)*4),'#121219');d=ImageDraw.Draw(sheet)
    for i,(num,im) in enumerate(stills):
        im.thumbnail(thumb);x=i%3*thumb[0];y=i//3*(thumb[1]+30);sheet.paste(im,(x,y+30));d.text((x+8,y+7),f'{num/24:.2f}s',fill='white')
    sheet.save(B/(name.replace('.mp4','-encoded-review.jpg')),quality=93)
for name in ['xiaofei-2d-fullbody.png','xiaofei-realistic-fullbody.png']:
    p=A/name;im=Image.open(p);assert im.mode=='RGBA';alpha=np.array(im.getchannel('A'));assert alpha.min()==0 and alpha.max()==255
    assert np.max(alpha[:10])==0 and np.max(alpha[-10:])==0
    bbox=im.getbbox();assert bbox[0]>0 and bbox[2]<im.width
    report['characters'].append(dict(file=name,size=im.size,mode=im.mode,alphaRange=[int(alpha.min()),int(alpha.max())],subjectBounds=bbox,sha256=hashlib.sha256(p.read_bytes()).hexdigest()))
for p in sorted(A.iterdir()):
    if p.is_file() and p.name!='verification.json':report['assets'].append(dict(file=p.name,bytes=p.stat().st_size,sha256=hashlib.sha256(p.read_bytes()).hexdigest()))
errors=[]
for p in [ROOT/'README.md',ROOT/'README.en.md',A/'production.md',ROOT/'tools/promo/README.md']:
    s=p.read_text(encoding='utf-8')
    for link in re.findall(r'\]\(([^)]+)\)',s):
        if link.startswith(('http:','https:','#','mailto:')):continue
        target=p.parent/link.split('#')[0]
        if not target.exists() and target.resolve()!=(A/'verification.json').resolve():errors.append(dict(file=str(p.relative_to(ROOT)),link=link))
report['links']={'checked':'README.md, README.en.md, production.md, tools/promo/README.md','missing':errors}
(A/'verification.json').write_text(json.dumps(report,ensure_ascii=False,indent=2),encoding='utf-8')
assert not errors,errors
print(json.dumps({'videos':report['videos'],'characters':report['characters'],'missingLinks':errors},indent=2))
