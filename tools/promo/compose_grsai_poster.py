"""Composite accurate app UI and typography over a grsai-created studio stage."""
from pathlib import Path
import hashlib,json,shutil
from PIL import Image,ImageDraw,ImageFont,ImageFilter,ImageOps

ROOT=Path(__file__).resolve().parents[2]
A=ROOT/'docs/media/v0.1.0';B=ROOT/'build/promo-20261201'
W,H=2048,1152
WHITE='#f5f0e8';AMBER='#ebba71';MUTED='#b9afa6'

def font(n,bold=False):return ImageFont.truetype('C:/Windows/Fonts/'+('msyhbd.ttc' if bold else 'msyh.ttc'),n)
def text(im,xy,s,n,color=WHITE,bold=False):ImageDraw.Draw(im).text(xy,s,font=font(n,bold),fill=color)
def fit(im,path,rect):
    x,y,w,h=rect;p=Image.open(path).convert('RGBA');p=ImageOps.contain(p,(w,h),Image.Resampling.LANCZOS);im.alpha_composite(p,(int(x+(w-p.width)/2),int(y+(h-p.height)/2)))

def main():
    stage=Image.open(B/'grsai-poster-stage.png').convert('RGB').resize((W,H),Image.Resampling.LANCZOS)
    im=stage.convert('RGBA')
    # A gentle directional scrim preserves generated material, protects copy contrast.
    shade=Image.new('RGBA',(W,H));pix=shade.load()
    for x in range(W):
        alpha=int(80*max(0,1-x/1100))
        for y in range(H):pix[x,y]=(9,8,14,alpha)
    im.alpha_composite(shade)
    icon=Image.open(ROOT/'core/src/main/res/mipmap-xxxhdpi/ic_launcher.png').convert('RGBA').resize((64,64),Image.Resampling.LANCZOS)
    im.alpha_composite(icon,(105,110))
    text(im,(188,120),'S P E K T R A M A T',31,WHITE,True)
    text(im,(100,270),'让暗房',100,WHITE,True)
    text(im,(100,395),'听懂你。',100,AMBER,True)
    text(im,(106,553),'光谱胶片 × 小菲智能体',37,WHITE)
    text(im,(106,620),'Your photographs. Your darkroom.',28,MUTED)
    d=ImageDraw.Draw(im);d.line((108,717,735,717),fill='#6e5540',width=2)
    for i,(num,label,detail) in enumerate([
        ('01','快速预览','代理预览 · 原片完整冲印'),
        ('02','小菲助手','自然语言操作 · 持续任务'),
        ('03','MCP 开放','外部智能体 · 插件扩展')]):
        yy=756+i*73
        text(im,(110,yy+3),num,22,AMBER)
        text(im,(160,yy),label,28,WHITE,True)
        text(im,(321,yy+3),detail,24,MUTED)
    # Phone: screenshot pixels remain unchanged; no AI-generated app labels.
    src=Image.open(A/'film.jpg').convert('RGBA');src=ImageOps.contain(src,(390,851),Image.Resampling.LANCZOS)
    px,py=925,157;pw,ph=src.width+28,src.height+28
    shadow=Image.new('RGBA',(W,H));sd=ImageDraw.Draw(shadow);sd.rounded_rectangle((px-10,py+30,px+pw+22,py+ph+30),45,fill=(0,0,0,170));shadow=shadow.filter(ImageFilter.GaussianBlur(22));im.alpha_composite(shadow)
    d=ImageDraw.Draw(im);d.rounded_rectangle((px,py,px+pw,py+ph),42,fill='#141315',outline='#8e8172',width=3)
    mask=Image.new('L',src.size);ImageDraw.Draw(mask).rounded_rectangle((0,0,src.width,src.height),28,fill=255)
    im.paste(src,(px+14,py+14),mask)
    # Use the user-requested 2D full-body Xiaofei, with alpha preserved.
    fit(im,A/'xiaofei-2d-fullbody.png',(1280,80,760,980))
    text(im,(110,1055),'ANDROID  /  GPL-3.0',24,AMBER)
    text(im,(1340,1080),'github.com/Knonoa/Spektramat',25,WHITE)
    png=A/'spektramat-grsai-poster-landscape.png';jpg=A/'spektramat-grsai-poster-landscape.jpg'
    im.convert('RGB').save(png);im.convert('RGB').save(jpg,quality=96,subsampling=0)
    review=im.convert('RGB');review.thumbnail((1440,810));review.save(B/'grsai-poster-review.jpg',quality=94)
    stageTarget=A/'grsai-poster-stage.jpg';stage.save(stageTarget,quality=95)
    manifest={'provider':'grsai','model':'nano-banana-2','requestedSize':'2048x1152','actualSize':list(im.size),'prompt':'../../../tools/promo/grsai-poster-prompt.txt','method':'Generated stage + authentic app screenshot + 2D Xiaofei + deterministic code typography','sourceStageSha256':hashlib.sha256((B/'grsai-poster-stage.png').read_bytes()).hexdigest(),'inputs':['film.jpg','xiaofei-2d-fullbody.png','core/src/main/res/mipmap-xxxhdpi/ic_launcher.png'],'outputs':[{'file':p.name,'bytes':p.stat().st_size,'sha256':hashlib.sha256(p.read_bytes()).hexdigest()} for p in [png,jpg,stageTarget]]}
    (A/'grsai-poster-production.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2),encoding='utf-8')
    print(png);print(jpg)

if __name__=='__main__':main()
