"""Prepare small, auditable assets. Original captures stay in ignored build/."""
from pathlib import Path
import hashlib,json,xml.etree.ElementTree as ET
from PIL import Image,ImageDraw,ImageFont

ROOT=Path(__file__).resolve().parents[2]
OUT=ROOT/'docs/media/v0.1.0'
BUILD=ROOT/'build/promo-20261201'
OUT.mkdir(parents=True,exist_ok=True)

sources={
 'xiaofei':'build/promo-20261201/screens/xiaofei.png',
 'models':'build/promo-20261201/screens/models.png',
 'settings':'build/promo-20261201/screens/settings.png',
 'film':'build/promo-20261201/screens/film.png',
 'creative':'build/promo-20261201/screens/creative.png',
 'table':'build/promo-20261201/screens/table.png',
 'queue':'build/promo-20261201/screens/queue.png',
 'camera':'build/xiaofei-final-visual/09-camera.png',
 'monitor':'build/xiaofei-final-visual/08-monitor.png',
}
manifest=[]
for name,rel in sources.items():
 p=ROOT/rel
 if not p.exists():continue
 im=Image.open(p).convert('RGB')
 # Only remove Android status strip. Preserve all app chrome and controls.
 im=im.crop((0,50,im.width,im.height));im.thumbnail((720,1562))
 target=OUT/(name+'.jpg');im.save(target,quality=93,subsampling=0)
 manifest.append(dict(name=name,source=rel,sourceSha256=hashlib.sha256(p.read_bytes()).hexdigest(),file=target.name,sha256=hashlib.sha256(target.read_bytes()).hexdigest(),capture='real Android emulator screen; debug build from merged source',transform='status bar removed; proportional downscale; JPEG'))

for i,name in enumerate(['01-portra','02-gold','03-velvia','04-trix','05-strip','06-filed','07-date']):
 p=ROOT/'build/blender-promo/processed'/(name+'.jpg')
 im=Image.open(p).convert('RGB');im.thumbnail((1000,1100));im.save(OUT/(name+'.jpg'),quality=93)
 manifest.append(dict(name=name,source=str(p.relative_to(ROOT)),file=name+'.jpg',sourceSha256=hashlib.sha256(p.read_bytes()).hexdigest(),note='existing app-engine render from earlier production; not MAGI output; recipe archived in build/blender-promo/processed/final-recipe.json'))

atlas=Image.open(ROOT/'core/src/main/res/drawable-nodpi/filin_pixel_pet.png')
res=ET.parse(ROOT/'core/src/main/res/values/filin_pet_clips.xml').getroot()
def arr(name):return [e.text for e in res.find("*[@name='"+name+"']")]
names=arr('filin_pet_clip_name');starts=list(map(int,arr('filin_pet_clip_start')))
clips={}
for key in ['idle_breathe','work_scan','think_ask','done_cheer']:
 n=names.index(key);a=starts[n];b=starts[n+1] if n+1<len(starts) else a+4
 clips[key]=[]
 for idx in range(a,b):
  cell=atlas.crop(((idx%8)*48,(idx//8)*48,(idx%8+1)*48,(idx//8+1)*48))
  target=OUT/f'pet-{key}-{idx-a}.png';cell.save(target);clips[key].append(target.name)
(OUT/'pet-clips.json').write_text(json.dumps(clips,indent=2),encoding='utf-8')
(OUT/'sources.json').write_text(json.dumps(manifest,ensure_ascii=False,indent=2),encoding='utf-8')
print('Prepared',len(manifest),'assets')
