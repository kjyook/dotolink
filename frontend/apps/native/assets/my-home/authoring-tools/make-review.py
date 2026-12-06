from pathlib import Path
from PIL import Image,ImageDraw,ImageFont
import json,hashlib,sys
R=Path(sys.argv[1]).resolve() if len(sys.argv)>1 else Path(__file__).resolve().parent.parent
# Resolve the bundled font from the script, even when ASSET_ROOT or cwd differs.
font_path=Path(__file__).resolve().parents[2]/'fonts'/'KakaoOTFRegular.otf'
font=ImageFont.truetype(str(font_path),13)
M=json.loads((R/'manifest.json').read_text()); V=R/'review'; cases=json.loads((V/'cases.json').read_text()); rooms=json.loads((V/'room-cases.json').read_text())
assert len(cases)==48
(V/'images').mkdir(exist_ok=True);(V/'.gitignore').write_text('images/\n')
for old in (V/'images').glob('*.webp'):
 if old.name not in {Path(c['image']).name for c in cases}:old.unlink()
# Earlier rejected matrices are preserved in Git history, not mixed with current coverage.
for pattern in ['body-outfit-*.jpg','body-accessory-*.jpg','outfit-accessory-*.jpg','maximal-*.jpg','contact-*.jpg']:
 for p in V.glob(pattern):p.unlink()
cache={}
def layer(l):
 path=l['file']
 if path not in cache:
  raw=(R/path).read_bytes(); assert hashlib.sha256(raw).hexdigest()==l['sha256'],path
  cache[path]=Image.open(R/path).convert('RGBA')
 return cache[path]
def composite(layers,size):
 im=Image.new('RGBA',size)
 for l in layers:im.alpha_composite(layer(l),(l['x'],l['y']))
 return im
page_size=4; tile=512; row=546; width=2*tile; height=2*row+30
image_meta=[]; sheets=[]
for page,start in enumerate(range(0,len(cases),page_size),1):
 sheet=Image.new('RGB',(width,height),'#f2ece3');draw=ImageDraw.Draw(sheet)
 draw.text((12,7),f'완성형 캐릭터 전수 · {page}/12 · {start+1:04}–{min(start+page_size,len(cases)):04}',font=font,fill='#34283b')
 for i,c in enumerate(cases[start:start+page_size]):
  assert len(c['layers'])==1
  im=layer(c['layers'][0]); target=V/c['image']
  raw=target.read_bytes();image_meta.append({'id':c['id'],'file':c['image'],'sha256':hashlib.sha256(raw).hexdigest(),'bytes':len(raw)})
  thumb=im.resize((tile,tile),Image.Resampling.LANCZOS);x=(i%2)*tile;y=(i//2)*row+30;sheet.paste(thumb,(x,y),thumb)
  body=M['items'][c['selection']['bodyId']]['name'];oid=c['selection']['outfitId'];outfit=M['items'][oid]['name'] if oid else '의상 없음'
  draw.text((x+5,y+tile+1),c['id']+' '+body+' · '+outfit,font=font,fill='#34283b')
 name=f'contact-{page:03}.jpg';sheet.save(V/name,quality=91);sheets.append(name)
 if page%10==0:print(f'Rendered {min(start+page_size,len(cases))}/{len(cases)}',flush=True)
room_sheet=Image.new('RGB',(1536,826),'#f2ece3')
for n,c in enumerate(rooms):
 room=composite(c['room'],(1024,768));avatar=composite(c['avatar'],(512,512));x,y,w,h=c['avatarRect'];room.alpha_composite(avatar.resize((w,h),Image.Resampling.LANCZOS),(x,y));thumb=room.resize((512,384),Image.Resampling.LANCZOS);x=(n%3)*512;y=(n//3)*413;room_sheet.paste(thumb,(x,y+28),thumb)
 ImageDraw.Draw(room_sheet).text((x+10,y+6),M['items'][c['selection']['home']['themeId']]['name']+' · '+M['items'][c['selection']['home']['slots']['resting']]['name'],font=font,fill='#34283b')
room_sheet.save(V/'rooms.jpg',quality=93)
(V/'rendered-index.json').write_text(json.dumps({'images':image_meta,'contactSheets':sheets,'rooms':6},ensure_ascii=False))
(V/'index.html').write_text((Path(__file__).with_name('review-gallery.html')).read_text())
print(json.dumps({'rendered':len(cases),'sheets':len(sheets),'rooms':len(rooms),'status':M['artworkStatus']}))
