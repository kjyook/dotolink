import hashlib, json, math
from pathlib import Path
from PIL import Image, ImageDraw
from shapely.geometry import shape, box
from shapely.ops import transform

BASE=Path(__file__).resolve().parents[5]/'assets/regional-vector'
OUT=BASE/'illustrated-region/source'
R=6378137.
project=lambda x,y,z=None:(R*math.radians(x),R*math.log(math.tan(math.pi/4+math.radians(y)/2)))
unproject=lambda x,y:(math.degrees(x/R),math.degrees(2*math.atan(math.exp(y/R))-math.pi/2))
bounds=[127.0298,37.53744728314696,127.0642,37.5526]
x0,y0=project(*bounds[:2]);x1,y1=project(*bounds[2:]);W=x1-x0;H=y1-y0
COS=math.cos(math.radians((bounds[1]+bounds[3])/2))
features=json.loads((BASE/'source/seongsu-input.json').read_text())['features']
features=[(f['properties'],transform(project,shape(f['geometry']))) for f in features]
def parts(g,kind):
 if g.is_empty:return []
 if g.geom_type==kind:return [g]
 return [p for x in getattr(g,'geoms',[]) for p in parts(x,kind)]
def guide(name,extent,width):
 a,b,c,d=extent;scale=width/(c-a);height=round((d-b)*scale)
 crop=box(*extent);im=Image.new('RGB',(width,height),'#eadbc1');draw=ImageDraw.Draw(im)
 coords=lambda points:[((x-a)*scale,(d-y)*scale) for x,y in points]
 def polygon(g,color,outline=None,stroke=2):
  for p in parts(g.intersection(crop),'Polygon'):
   draw.polygon(coords(p.exterior.coords),fill=color)
   if outline:draw.line(coords(p.exterior.coords),fill=outline,width=stroke,joint='curve')
   for ring in p.interiors:draw.polygon(coords(ring.coords),fill='#eadbc1')
 items=[(p,g) for p,g in features if g.intersects(crop)]
 for p,g in items:
  if p['kind']=='green':polygon(g,'#b6c082')
  if p['kind']=='water':polygon(g,'#94bab4')
 for p,g in items:
  if p['kind']=='road':polygon(g.buffer(p['widthMeters']/2/COS,join_style='round'),'#f5e5c8','#bdab86',max(1,round(scale*.4)))
 for p,g in items:
  if p['kind']=='building':
   n=int(hashlib.sha256(p['osmId'].encode()).hexdigest()[:8],16)
   polygon(g,['#bb7857','#bb9679','#c99169','#ccbca1'][n%4],'#5d4939',max(1,round(scale*.55)))
 im.save(OUT/f'{name}-guide.png')
 return {'id':name,'mercatorBounds':extent,'bounds':[*unproject(a,b),*unproject(c,d)],'guideSize':[width,height],'counts':{k:sum(p['kind']==k for p,g in items) for k in ['building','road','green','water']}}
meta={'bounds':bounds,'mercatorBounds':[x0,y0,x1,y1],'groundSize':[W*COS,H*COS],'grid':[4,4],'sourceSnapshotSha256':hashlib.sha256((BASE/'source/seongsu-input.json').read_bytes()).hexdigest(),'panels':[]}
for row in range(4):
 for col in range(4):
  extent=[x0+W*col/4,y1-H*(row+1)/4,x0+W*(col+1)/4,y1-H*row/4]
  meta['panels'].append(guide(f'panel-{row}-{col}',extent,3840))
guide('region',[x0,y0,x1,y1],3840)
(OUT/'grid.json').write_text(json.dumps(meta,indent=2)+'\n')
print(json.dumps({'groundSize':meta['groundSize'],'panels':[{k:p[k] for k in ['id','guideSize','counts']} for p in meta['panels']]},indent=2))
