"""Compose posters from the actual UI and approved character art."""
from pathlib import Path
import shutil
from PIL import Image
from render import A,B,base,txt,screen,paste_fit,WHITE,MUTED,AMBER,box

def main():
    for p in [False,True]:
        im=base(p).copy();w,h=im.size
        if p:
            txt(im,75,100,'SPEKTRAMAT',70,WHITE,True)
            txt(im,75,220,'让暗房听懂你',65,AMBER,True)
            txt(im,75,335,'Meet Xiaofei. Make it yours.',30,MUTED)
            paste_fit(im,'xiaofei-realistic-fullbody.png',(360,500,690,1100))
            screen(im,'film.jpg',60,530,980)
            txt(im,75,1650,'光谱胶片  ·  智能体  ·  MCP',36,WHITE,True)
            txt(im,75,1735,'Android / GPL-3.0',27,AMBER)
        else:
            txt(im,90,160,'SPEKTRAMAT',90,WHITE,True)
            txt(im,90,300,'让暗房听懂你',70,AMBER,True)
            txt(im,90,415,'Meet Xiaofei. Make it yours.',30,MUTED)
            txt(im,90,610,'光谱胶片  ·  智能体  ·  MCP',36,WHITE,True)
            txt(im,90,700,'代理快速预览 / 原片完整冲印',30,WHITE)
            txt(im,90,810,'Android / GPL-3.0',27,AMBER)
            paste_fit(im,'xiaofei-realistic-fullbody.png',(1240,80,650,940))
            screen(im,'film.jpg',875,150,760)
        txt(im,75 if p else 90,h-80,'github.com/Knonoa/Spektramat',27,MUTED)
        im.save(A/('cover-portrait.jpg' if p else 'cover-landscape.jpg'),quality=94)
    im=base(False).copy()
    txt(im,80,55,'小菲 / XIAOFEI',53,WHITE,True)
    txt(im,80,145,'同一个暗房助手，两种视频造型',28,AMBER)
    paste_fit(im,'xiaofei-2d-fullbody.png',(100,215,760,730))
    paste_fit(im,'xiaofei-realistic-fullbody.png',(1040,215,760,730))
    txt(im,470,960,'2D / 动画立绘',31,WHITE,False,'mt')
    txt(im,1430,960,'写实 / 真人 Cosplay 风格',31,WHITE,False,'mt')
    im.save(A/'xiaofei-design.jpg',quality=94)
    im=base(False).copy()
    txt(im,75,65,'小菲，让暗房听懂你',60,WHITE,True)
    txt(im,75,160,'Persistent tasks. Your models. One MCP workflow.',28,MUTED)
    for name,x in [('xiaofei.jpg',740),('models.jpg',1100),('queue.jpg',1460)]:screen(im,name,x,245,690)
    paste_fit(im,'xiaofei-2d-fullbody.png',(40,290,660,660))
    txt(im,75,995,'真实 Android 页面 · 对话 / 模型与思考程度 / 后台冲印队列',25,AMBER)
    im.save(A/'features-xiaofei.jpg',quality=94)
    rejected=A/'xiaofei-3d-fullbody.png'
    if rejected.exists():shutil.move(str(rejected),str(B/'xiaofei-3d-stylized-rejected.png'))
    print('Posters and character board saved')

if __name__=='__main__':main()
