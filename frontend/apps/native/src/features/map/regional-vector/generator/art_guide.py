import json, math, hashlib
from pathlib import Path
from PIL import Image, ImageDraw
from shapely.geometry import shape, box
from shapely.ops import transform
base=Path(__file__).resolve().parents[5]/'assets/regional-vector'
out=base/'illustrated-200m/source'
R=6378137.;center=[127.0405,37.54675]
project=lambda x,y,z=None:(R*math.radians(x),R*math.log(math.tan(math.pi/4+math.radians(y)/2)))
unproject=lambda x,y:(math.degrees(x/R),math.degrees(2*math.atan(math.exp(y/R))-math.pi/2))
cx,cy=project(*center);h=100/math.cos(math.radians(center[1]));extent=[cx-h,cy-h,cx+h,cy+h]
x0,y0,x1,y1=extent;crop=box(*extent);scale=2048/(x1-x0)
geo=[*unproject(x0,y0),*unproject(x1,y1)]
image=Image.new('RGB',(2048,2048),'#eadbc1');d=ImageDraw.Draw(image)
coords=lambda points:[((x-x0)*scale,(y1-y)*scale) for x,y in points]
def parts(g,kind):
 if g.is_empty:return []
 if g.geom_type==kind:return [g]
 return [p for x in getattr(g,'geoms',[]) for p in parts(x,kind)]
def polygon(g,fill,outline=None,width=2):
 for p in parts(g.intersection(crop),'Polygon'):
  d.polygon(coords(p.exterior.coords),fill=fill)
  if outline:d.line(coords(p.exterior.coords),fill=outline,width=width,joint='curve')
  for ring in p.interiors:
   d.polygon(coords(ring.coords),fill='#eadbc1')
features=json.loads((base/'source/seongsu-input.json').read_text())['features']
features=[(f['properties'],transform(project,shape(f['geometry']))) for f in features]
items=[(p,g) for p,g in features if g.intersects(crop)]
for p,g in items:
 if p['kind']=='green':polygon(g,'#b6c082')
 if p['kind']=='water':polygon(g,'#94bab4')
for p,g in items:
 if p['kind']=='road':polygon(g.buffer(p['widthMeters']/2/math.cos(math.radians(center[1])),join_style='round'), '#f5e5c8','#bdab86',3)
for p,g in items:
 if p['kind']=='building':
  n=int(hashlib.sha256(p['osmId'].encode()).hexdigest()[:8],16)
  polygon(g,['#bb7857','#bb9679','#c99169','#ccbca1'][n%4],'#5d4939',5)
for f in json.loads((base/'seoul-forest-details-v2.json').read_text())['features']:
 if f['properties']['kind']!='plant':continue
 p=transform(project,shape(f['geometry']))
 if crop.contains(p):
  x,y=coords([(p.x,p.y)])[0];radius=f['properties']['radius']*scale*.75/math.cos(math.radians(center[1]))
  d.ellipse([x-radius,y-radius,x+radius,y+radius],fill='#758752',outline='#617347',width=2)
image.save(out/'guide.png')
meta={'center':center,'groundWidthMeters':200,'groundHeightMeters':200,'mercatorBounds':extent,'bounds':geo,'size':[2048,2048],'corners':[[geo[0],geo[3]],[geo[2],geo[3]],[geo[2],geo[1]],[geo[0],geo[1]]],'sourceSnapshotSha256':hashlib.sha256((base/'source/seongsu-input.json').read_bytes()).hexdigest(),'counts':{kind:sum(p['kind']==kind for p,g in items)for kind in ['building','road','green','water']}}
(out/'georeference.json').write_text(json.dumps(meta,indent=2)+'\n');print(json.dumps(meta,indent=2))
