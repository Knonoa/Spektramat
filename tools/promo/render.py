"""30 s product film: authentic UI + code motion + MAGI inserts.

python tools/promo/render.py --proof
python tools/promo/render.py --orientation both
Generated media sources and limitations: docs/media/v0.1.0/production.md.
"""
from pathlib import Path
from functools import lru_cache
import argparse, math, subprocess, wave, json, hashlib
import cv2, numpy as np, imageio_ffmpeg
from PIL import Image, ImageDraw, ImageFont, ImageOps

ROOT=Path(__file__).resolve().parents[2]
A=ROOT/'docs/media/v0.1.0'; B=ROOT/'build/promo-20261201'
FPS=24; DURATION=30
WHITE='#f3eee5'; MUTED='#b0aaa3'; AMBER='#ecb864'; PLUM='#a58cba'
SCENES=[(0,2,'intro'),(2,6,'film'),(6,10,'agent'),(10,14,'queue'),(14,18,'mcp'),(18,20.5,'looks'),(20.5,22,'date'),(22,24,'table'),(24,26,'capture'),(26,30,'end')]

@lru_cache(180)
def font(n,bold=False):
    return ImageFont.truetype('C:/Windows/Fonts/'+('msyhbd.ttc' if bold else 'msyh.ttc'),max(10,int(n)))

@lru_cache(80)
def asset(name): return Image.open(A/name).convert('RGBA')

@lru_cache(180)
def sized(name,w,h):
    return ImageOps.contain(asset(name),(max(1,int(w)),max(1,int(h))),Image.Resampling.LANCZOS)

def ease(v): v=min(1,max(0,v)); return 1-(1-v)**3
def smooth(v): return (1-math.cos(math.pi*min(1,max(0,v))))/2
def txt(im,x,y,s,n=32,fill=WHITE,bold=False,anchor=None):
    ImageDraw.Draw(im).text((int(x),int(y)),s,font=font(n,bold),fill=fill,anchor=anchor)
def box(im,rect,fill='#252323',r=24,outline=None,width=2):
    ImageDraw.Draw(im).rounded_rectangle(tuple(map(int,rect)),r,fill=fill,outline=outline,width=width)
def paste_fit(im,name,rect):
    x,y,w,h=map(int,rect); p=sized(name,w,h); im.paste(p,(x+(w-p.width)//2,y+(h-p.height)//2),p)
def chip(im,x,y,s,color=AMBER):
    w=ImageDraw.Draw(im).textlength(s,font=font(24))+36
    box(im,(x,y,x+w,y+44),'#302c28',18);txt(im,x+18,y+6,s,24,color)
def screen(im,name,x,y,h):
    p=sized(name,999,h-24); w=p.width+24
    box(im,(x-10,y+14,x+w+10,y+h+22),'#090909',44)
    box(im,(x,y,x+w,y+h),'#46413e',34,outline='#6c6257')
    im.paste(p,(int(x+12),int(y+12)),p)
    return w

class Clip:
    def __init__(self,name):self.cap=cv2.VideoCapture(str(B/name));self.last=-1;self.im=None
    def frame(self,t):
        i=min(129,max(0,int(t*25)))
        if i!=self.last:
            if i!=self.last+1:self.cap.set(cv2.CAP_PROP_POS_FRAMES,i)
            ok,fr=self.cap.read()
            if ok:self.im=Image.fromarray(cv2.cvtColor(fr,cv2.COLOR_BGR2RGB));self.last=i
        return self.im

CLIPS={}
def video(im,name,t,opacity=.6):
    if name not in CLIPS:CLIPS[name]=Clip(name)
    frame=CLIPS[name].frame(t)
    if frame is None:return
    p=ImageOps.fit(frame,im.size,Image.Resampling.BILINEAR)
    im.paste(Image.blend(im,p,opacity))

@lru_cache(2)
def base(portrait):
    w,h=(1080,1920) if portrait else (1920,1080)
    yy,xx=np.mgrid[0:h,0:w]; glow=np.exp(-(((xx/w-.67)/.6)**2+((yy/h-.48)/.7)**2))
    rgb=np.zeros((h,w,3),np.uint8)
    for c,(b,k) in enumerate(zip([16,17,22],[24,15,9])):rgb[:,:,c]=b+k*glow
    return Image.fromarray(rgb)

def header(im,p,k,title,en):
    x,y=(70,110) if p else (100,145)
    txt(im,x,y,k,24,AMBER)
    txt(im,x,y+52,title,64 if p else 70,WHITE,True)
    txt(im,x,y+145,en,27,MUTED)

def foot(im,p,s='真实 App 页面 · 演示节奏经过剪辑'):
    txt(im,70 if p else 100,im.height-54,s,22,MUTED)

def pet(im,x,y,t,status):
    clips=json.loads((A/'pet-clips.json').read_text()); key={'…':'work_scan','?':'think_ask','!':'done_cheer'}[status]
    arr=clips[key]; paste_fit(im,arr[int(t*7)%len(arr)],(x,y+30,148,148))
    box(im,(x+45,y-20,x+116,y+40),'#f3eee5',22);txt(im,x+80,y-18,status,34,'#3b2d40',True,'mt')

def frame(t,p=False):
    im=base(p).copy();w,h=im.size
    start,end,key=next(s for s in SCENES if s[0]<=t<s[1]);u=t-start;v=u/(end-start)
    enter=ease(u/.6)
    if key=='intro':
        video(im,'01-lightbox.mp4',u+.2,.62)
        txt(im,w/2,h*.32,'SPEKTRAMAT',76 if p else 106,WHITE,True,'mt')
        txt(im,w/2,h*.32+125,'让暗房听懂你',56 if p else 64,WHITE,True,'mt')
        txt(im,w/2,h*.32+215,'Your photographs. Your darkroom. Your assistant.',25,MUTED,False,'mt')
        chip(im,70 if p else 100,h-150,'ANDROID  /  OPEN SOURCE')
    elif key=='film':
        header(im,p,'01 / THE PHOTOGRAPH','从原片，到自己的色彩','Fast previews. Full-resolution development.')
        if p:
            screen(im,'film.jpg' if u<2.5 else 'creative.jpg',305+int((1-enter)*250),455,1150)
            for i,s in enumerate(['低分辨率代理 · GPU LUT 快速预览','导出回读原片 · 完整胶片冲印']):
                chip(im,95,1640+i*62,s)
        else:
            screen(im,'film.jpg' if u<2.5 else 'creative.jpg',1160+int((1-enter)*300),95,865)
            for i,(s,e) in enumerate([('快速预览','Low-resolution proxy + GPU LUT'),('原片冲印','Full original + complete photo engine')]):
                y=475+i*155;txt(im,110,y,s,42,AMBER if u>i*.6 else MUTED,True);txt(im,110,y+62,e,26,MUTED)
            txt(im,110,850,'25 款胶片  ·  27 个 LUT 外观  ·  9 款相纸',29,WHITE)
        foot(im,p)
    elif key=='agent':
        header(im,p,'02 / MEET XIAOFEI','小菲，你的暗房助手','Tell her what you want to make.')
        if p:
            screen(im,'xiaofei.jpg',480,470,1100)
            paste_fit(im,'xiaofei-2d-fullbody.png',(0,600+(1-enter)*120,500,970))
            bx,by,bw=75,1585,930
        else:
            screen(im,'xiaofei.jpg',1200,100,865)
            paste_fit(im,'xiaofei-2d-fullbody.png',(670,265+(1-enter)*120,490,715))
            bx,by,bw=100,450,550
        box(im,(bx,by,bx+bw,by+160),'#333039',24,outline='#76627f')
        txt(im,bx+25,by+23,'套用 Portra 400，加入日期后背',27,WHITE)
        txt(im,bx+25,by+72,'然后把选中的照片批量冲印。',27,WHITE)
        txt(im,bx,by-45,'示例指令 · 操作流程示意',23,AMBER)
        status='…' if u<1.7 else '?' if u<2.7 else '!'
        if p:pet(im,110,1360,u,status)
        else:
            pet(im,125,715,u,status)
            txt(im,300,780,{'…':'正在处理','?':'等待你的确认','!':'完成，等你查看'}[status],32,WHITE)
        foot(im,p,'真实页面 + 指令流程示意 · 系统权限与敏感操作需确认')
    elif key=='queue':
        header(im,p,'03 / KEEP CREATING','关掉对话，任务继续','Come back to the progress, not to the beginning.')
        if p:
            screen(im,'queue.jpg',300,465,1150)
            x,y=80,1640; gap=310
        else:
            screen(im,'queue.jpg',1180,95,865)
            x,y=100,470;gap=0
        for i,s in enumerate(['提交任务','继续调整','回来看进度']):
            xx=x+i*gap; yy=y if p else y+i*130
            box(im,(xx,yy,xx+(280 if p else 620),yy+90),'#2c2a30',22,outline=AMBER if u>i*.8 else '#484148')
            txt(im,xx+24,yy+22,f'0{i+1}  {s}',31,WHITE)
        foot(im,p,'真实冲印队列 · 后台受 Android 与厂商电源管理约束')
    elif key=='mcp':
        video(im,'02-spectrum.mp4',u,.36)
        header(im,p,'04 / CONNECT YOUR TOOLS','一个暗房，多种智能体','MCP tools. Providers. Extensible plugins.')
        if p:
            screen(im,'models.jpg',505,470,1050);nx,ny=65,620
        else:
            screen(im,'models.jpg',1220,95,865);nx,ny=100,450
        labels=['小菲 / 外部 Agent','MCP 工具','照片 · 项目 · 配方','冲印 · 观片 · 拍摄']
        for i,s in enumerate(labels):
            yy=ny+i*135;ww=420 if p else 820
            if i:ImageDraw.Draw(im).line((nx+ww/2,yy-45,nx+ww/2,yy),fill=AMBER,width=3)
            box(im,(nx,yy,nx+ww,yy+90),'#242328',24,outline=AMBER if u>i*.45 else '#5a5058')
            txt(im,nx+ww/2,yy+22,s,30,WHITE,False,'mt')
        if p:txt(im,75,1660,'MCP 可独立开启；小菲可随时关闭',30,WHITE)
        else:txt(im,100,955,'MCP 可独立开启；小菲可随时关闭',23,MUTED)
        foot(im,p,'模型由用户配置 · 对话与工具结果可能发送至所选服务商')
    elif key=='looks':
        names=['01-portra','02-gold','03-velvia','04-trix','05-strip','06-filed','07-date']
        labels=['PORTRA 400','GOLD 200','VELVIA 50','TRI-X 400','PORTRA 400 / 135','PORTRA 400 / FILED','PORTRA 400 / DATE']
        idx=min(9,int(u*4))%7;name=names[idx]
        txt(im,70 if p else 100,90,'05 / FILM IN MOTION',26,AMBER)
        txt(im,w/2,160,'让同一张照片，拥有不同性格',45,WHITE,True,'mt')
        # A fast physical gate advance; image rests in a fixed center position.
        phase=(u*4)%1;off=(1-ease(phase/.25))*100
        rr=(95,350+off,890,1270) if p else (580,265+off,760,650)
        paste_fit(im,name+'.jpg',rr)
        txt(im,w/2,h-130,labels[idx],36,AMBER,True,'mt')
        foot(im,p,'每秒 4 张 · 同一 AI 原片经既有 App 引擎渲染的存档成片')
    elif key=='date':
        txt(im,70 if p else 100,90,'06 / THE DATE, IN LIGHT',26,AMBER)
        txt(im,w/2,160,'把日期，印进光里',52,WHITE,True,'mt')
        src=asset('07-date.jpg'); z=smooth(v); crop=(int(src.width*.52*z),int(src.height*.40*z),src.width,src.height)
        detail=src.crop(crop); area=(100,380,880,1000) if p else (440,280,1040,610)
        x,y,ww,hh=area;q=ImageOps.contain(detail,(ww,hh),Image.Resampling.LANCZOS);im.paste(q,(x+(ww-q.width)//2,y+(hh-q.height)//2),q)
        txt(im,w/2,h-150,'大小  ·  亮度  ·  漏光  ·  辉光',30,AMBER,False,'mt')
        foot(im,p,'放大真实成片内的日期区域 · 不额外合成日期数字')
    elif key=='table':
        header(im,p,'07 / THE WHOLE ROLL','一卷照片，一起看','Unified frame and borders. Originals preserved.')
        if p:screen(im,'table.jpg',590,470,1000);rx,ry=70,700;rw=470;rh=150
        else:screen(im,'table.jpg',1260,95,865);rx,ry=100,430;rw=1000;rh=190
        for row in range(2):
            yy=ry+row*(rh+120);box(im,(rx,yy,rx+rw,yy+rh),'#191719',10)
            for k in range(4):
                cw=(rw-25)/4;xx=rx+10+k*cw
                paste_fit(im,['01-portra.jpg','02-gold.jpg','03-velvia.jpg','04-trix.jpg'][k],(xx,yy+23,cw-8,rh-46))
            if row==0:
                d=ImageDraw.Draw(im)
                for xx in range(int(rx+12),int(rx+rw-10),24):
                    for yy2 in [yy+5,yy+rh-16]:d.rounded_rectangle((xx,yy2,xx+12,yy2+10),2,fill='#c3bba2')
            txt(im,rx,yy+rh+14,'135 / 整卷' if row==0 else '120 / 无齿孔',24,AMBER)
        if p:txt(im,70,1540,'每行数量自由调整',32,WHITE)
        foot(im,p,'真实观片台页面 + 整卷排布示意 · 统一设置为临时修改')
    elif key=='capture':
        video(im,'03-capture.mp4',u+1,.4)
        header(im,p,'08 / FROM CAMERA TO DARKROOM','继续拍，暗房继续工作','Save the original first. Develop in the background.')
        if p:
            screen(im,'camera.jpg',100,480,1050);screen(im,'monitor.jpg',590,580,1000)
        else:
            screen(im,'camera.jpg',850,230,730);screen(im,'monitor.jpg',1320,300,650)
            txt(im,100,520,'手机拍摄',44,WHITE,True);txt(im,100,600,'Sony USB 联机',40,WHITE,True)
        foot(im,p,'相机来自模拟器 · USB 页面为未连接状态 · 氛围片段由 MAGI-2 生成')
    elif key=='end':
        if p:
            txt(im,70,110,'SPEKTRAMAT',68,WHITE,True)
            txt(im,70,230,'你的照片，你的暗房。',44,AMBER,True)
            paste_fit(im,'xiaofei-realistic-fullbody.png',(300,420+(1-enter)*150,720,1150))
            screen(im,'settings.jpg',55,550,860)
            txt(im,70,1610,'简体中文  /  繁體中文  /  English',28,WHITE)
            txt(im,70,1690,'光谱胶片  +  小菲  +  MCP',35,WHITE,True)
            txt(im,70,1770,'Android · GPL-3.0',27,AMBER)
        else:
            txt(im,100,190,'SPEKTRAMAT',92,WHITE,True)
            txt(im,100,340,'你的照片，你的暗房。',59,AMBER,True)
            txt(im,100,460,'Your photographs. Your darkroom.',29,MUTED)
            paste_fit(im,'xiaofei-realistic-fullbody.png',(1110,70+(1-enter)*150,720,940))
            txt(im,100,650,'光谱胶片  +  小菲  +  MCP',39,WHITE,True)
            txt(im,100,745,'简体中文  /  繁體中文  /  English',27,WHITE)
            txt(im,100,825,'Android · GPL-3.0',28,AMBER)
        txt(im,70 if p else 100,h-70,'github.com/Knonoa/Spektramat',25,MUTED)
    # Short fades at edits, without obscuring feature content for long.
    if start>0 and u<.125:im=Image.blend(base(p),im,u/.125)
    if t>29.8:im=Image.blend(im,base(p),(t-29.8)/.2*.6)
    return im

def score():
    sr=48000;n=sr*DURATION;time=np.arange(n)/sr;out=np.zeros(n)
    # Original 120 BPM instrumental: soft four-on-floor, brushed hats, warm arpeggio.
    for b in np.arange(0,DURATION,.5):
        k=int(b*sr);tt=np.arange(min(int(.3*sr),n-k))/sr
        out[k:k+len(tt)]+=.20*np.sin(2*np.pi*(52*tt+4*(1-np.exp(-tt*35))))*np.exp(-tt*16)
    rng=np.random.default_rng(20261201)
    for b in np.arange(.25,DURATION,.25):
        k=int(b*sr);ln=min(2400,n-k);tt=np.arange(ln)/sr
        noise=rng.normal(0,1,ln);noise=np.r_[0,np.diff(noise)]
        out[k:k+ln]+=.025*noise*np.exp(-tt*70)
    notes=[220,261.6256,329.6276,391.9954,329.6276,261.6256,293.6648,329.6276]
    for i,b in enumerate(np.arange(0,DURATION,.25)):
        k=int(b*sr);tt=np.arange(min(int(.7*sr),n-k))/sr;f=notes[i%8]
        env=(1-np.exp(-tt*90))*np.exp(-tt*7)
        out[k:k+len(tt)]+=.075*env*(np.sin(2*np.pi*f*tt)+.25*np.sin(4*np.pi*f*tt))
    out*=np.minimum(1,time/.4)*np.minimum(1,(DURATION-time)/.8)
    out=np.tanh(out*1.5);stereo=np.column_stack((out,np.roll(out,170)))*.8
    path=B/'original-score.wav'
    with wave.open(str(path),'wb') as wav:
        wav.setnchannels(2);wav.setsampwidth(2);wav.setframerate(sr);wav.writeframes((stereo*32767).astype('<i2').tobytes())
    return path

def render(p):
    name='spektramat-v010-portrait.mp4' if p else 'spektramat-v010-landscape.mp4'
    w,h=(1080,1920) if p else (1920,1080)
    soundtrack=A/'spektramat-soundtrack-v2.m4a'
    if not soundtrack.exists():soundtrack=B/'original-score.wav'
    cmd=[imageio_ffmpeg.get_ffmpeg_exe(),'-y','-loglevel','error','-f','rawvideo','-pix_fmt','rgb24','-s',f'{w}x{h}','-r',str(FPS),'-i','-','-i',str(soundtrack),'-c:v','libx264','-preset','fast','-crf','21','-pix_fmt','yuv420p','-c:a','aac','-b:a','192k','-t','30','-movflags','+faststart',str(A/name)]
    proc=subprocess.Popen(cmd,stdin=subprocess.PIPE)
    try:
        for i in range(FPS*DURATION):
            proc.stdin.write(frame(i/FPS,p).tobytes())
            if i%120==0:print(name,i,'/',FPS*DURATION,flush=True)
    finally:proc.stdin.close()
    if proc.wait():raise RuntimeError('ffmpeg failed')
    print('Saved',A/name,flush=True)

def proof():
    times=[1,3.5,7.3,9.3,12,16,18.6,21.3,23,25,28]
    for p in [False,True]:
        thumb=(480,854) if p else (640,360);sheet=Image.new('RGB',(thumb[0]*3,(thumb[1]+32)*math.ceil(len(times)/3)),'#111115')
        for i,t in enumerate(times):
            im=frame(t,p);im.thumbnail(thumb);x=i%3*thumb[0];y=i//3*(thumb[1]+32);sheet.paste(im,(x,y+32));txt(sheet,x+12,y,str(t)+' s',20)
        sheet.save(B/('proof-portrait.jpg' if p else 'proof-landscape.jpg'),quality=92)

if __name__=='__main__':
    ap=argparse.ArgumentParser();ap.add_argument('--proof',action='store_true');ap.add_argument('--orientation',choices=['both','portrait','landscape'],default='both');args=ap.parse_args()
    B.mkdir(parents=True,exist_ok=True)
    if args.proof:proof()
    else:
        score()
        for p in ([False,True] if args.orientation=='both' else [args.orientation=='portrait']):render(p)
