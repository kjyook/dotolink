"""Audit georeferenced runtime pages, transparent edges and deterministic export."""
import io,json,math,struct,unittest
from PIL import Image,ImageChops,ImageStat
from regional_art_pages import ROOT,ASSETS,export,digest,R

class RegionalArtAudit(unittest.TestCase):
 @classmethod
 def setUpClass(cls):
  cls.files,cls.modules,cls.atlas=export();cls.m=json.loads(cls.files['manifest.json'])
 def test_reproducible_provenance_and_actual_encoded_budget(self):
  other,modules,_=export();self.assertEqual(other,self.files);self.assertEqual(modules,self.modules)
  for name,raw in self.files.items():self.assertEqual(raw,(ROOT/name).read_bytes(),name)
  self.assertEqual(self.modules,(ROOT.parents[2]/'src/features/map/regional-vector/art-modules.ts').read_text())
  self.assertEqual(self.m['sourceSnapshotSha256'],digest((ASSETS/'source/seongsu-input.json').read_bytes()))
  grid=json.loads((ROOT/'source/grid.json').read_bytes())
  self.assertEqual(self.m['bounds'],grid['bounds']);self.assertEqual(self.m['mercatorBounds'],grid['mercatorBounds'])
  self.assertEqual(self.m['gridSha256'],digest((ROOT/'source/grid.json').read_bytes()))
  master=json.loads((ROOT/'source/master.json').read_bytes())
  self.assertEqual(self.m['master'],master)
  self.assertEqual(master['artworkSha256'],digest((ROOT/'source/master-artwork.jpg').read_bytes()))
  self.assertEqual(master['method'],'painted-image-composition')
  self.assertEqual(master['generatorSha256'],digest(__import__('pathlib').Path(__file__).with_name('regional_art_master.py').read_bytes()))
  self.assertEqual(len(master['paintedSources']),17)
  for source in master['paintedSources']:
   self.assertEqual(source['sha256'],digest((ASSETS/source['file']).read_bytes()))
  self.assertEqual(len(master['paintingRepairs']),20)
  self.assertEqual(len(master['paintedRetouches']),4)
  snapshot=json.loads((ASSETS/'source/seongsu-input.json').read_bytes())
  stations={f['properties']['osmId'] for f in snapshot['features'] if f['properties'].get('category')=='train_station'}
  for item in master['paintedRetouches']:
   x0,y0,x1,y1=item['crop'];mask=Image.open(ASSETS/item['files']['mask']['file'])
   self.assertEqual(mask.mode,'L');self.assertEqual(mask.size,(x1-x0,y1-y0))
   self.assertEqual(mask.getextrema(),(0,255))
   self.assertTrue(set(item['osmIds'])<=stations)
  for repair in [*master['paintingRepairs'],*master['paintedRetouches']]:
   for source in [*repair['files'].values(),repair['prompt']]:
    self.assertEqual(source['sha256'],digest((ASSETS/source['file']).read_bytes()))
  for p in self.m['panels']:
   self.assertEqual(p['artworkSha256'],digest((ROOT/f"source/{p['id']}.png").read_bytes()))
   self.assertEqual(p['guideSha256'],digest((ROOT/f"source/{p['id']}-guide.png").read_bytes()))
  total=0
  for e in self.m['entries']:
   raw=self.files[e['file']];im=Image.open(io.BytesIO(raw))
   self.assertEqual(list(im.size),[e['width'],e['height']]);self.assertEqual(digest(raw),e['sha256']);self.assertEqual(len(raw),e['encodedBytes'])
   self.assertLessEqual(max(im.size),2048);total+=len(raw)
  self.assertLessEqual(total,96*1024**2)
  self.assertEqual(len(self.m['entries']),44)
  self.assertNotIn('/source/',self.modules);self.assertNotIn('illustrated-200m/',self.modules)
 def test_full_tile_quads_exact_edges_and_content_coverage(self):
  world=math.pi*R
  for role in ['overview','middle','detail','focus']:
   entries=[e for e in self.m['entries'] if e['role']==role]
   bound=self.m['focus']['mercatorBounds'] if role=='focus' else self.m['mercatorBounds']
   area=0;seen=set();bytile={tuple(e['tile']):e for e in entries}
   for e in entries:
    z,x,y=e['tile'];step=world*2/2**z
    self.assertNotIn((x,y),seen);seen.add((x,y))
    a,b,c,d=e['mercatorBounds'];ca,cb,cc,cd=e['contentMercatorBounds']
    self.assertEqual([a,b,c,d],[-world+x*step,world-(y+1)*step,-world+(x+1)*step,world-y*step])
    self.assertAlmostEqual(c-a,d-b,places=6)
    self.assertEqual(e['gutter'],4 if role=='focus' else 2)
    ra,rb,rc,rd=e['renderMercatorBounds'];g=e['gutter']
    pixel=(c-a)/(e['width']-2*g)
    for actual,expected in zip([ra,rb,rc,rd],[a-g*pixel,b-g*pixel,c+g*pixel,d+g*pixel]):
     self.assertAlmostEqual(actual,expected,places=7)
    self.assertAlmostEqual((rc-ra)/e['width'],pixel,places=8)
    self.assertEqual([ca,cb,cc,cd],[max(a,bound[0]),max(b,bound[1]),min(c,bound[2]),min(d,bound[3])])
    area+=(cc-ca)*(cd-cb)
    if (z,x+1,y) in bytile:
     right=bytile[z,x+1,y];self.assertEqual(e['logicalCorners'][1],right['logicalCorners'][0]);self.assertEqual(e['logicalCorners'][2],right['logicalCorners'][3])
     self.assertGreater(e['renderMercatorBounds'][2],right['renderMercatorBounds'][0])
    if (z,x,y+1) in bytile:
     bottom=bytile[z,x,y+1];self.assertEqual(e['logicalCorners'][3],bottom['logicalCorners'][0]);self.assertEqual(e['logicalCorners'][2],bottom['logicalCorners'][1])
     self.assertLess(e['renderMercatorBounds'][1],bottom['renderMercatorBounds'][3])
    # RN passes float32 coordinates. Quantization must stay within 1m of the
    # tile grid, unlike the former page spanning several renderer cells.
    for (lon,lat),(mx,my) in zip(e['logicalCorners'],[(a,d),(c,d),(c,b),(a,b)]):
     f=lambda n:struct.unpack('f',struct.pack('f',n))[0]
     self.assertLess(abs(R*math.radians(f(lon))-mx),1)
     self.assertLess(abs(R*math.log(math.tan(math.pi/4+math.radians(f(lat))/2))-my),1)
    # Reproduce the bridge float conversion and native image-source tile
    # selection. Small float32 excursions are allowed; crossing full cells is not.
    f=lambda n:struct.unpack('f',struct.pack('f',n))[0]
    xy=[((f(lon)+180)/360,(1-math.log(math.tan(math.pi/4+math.radians(f(lat))/2))/math.pi)/2) for lon,lat in e['corners']]
    xmin=min(v[0] for v in xy);xmax=max(v[0] for v in xy)
    ymin=min(v[1] for v in xy);ymax=max(v[1] for v in xy)
    nz=math.floor(-math.log2(max(xmax-xmin,ymax-ymin)));n=2**nz
    cx=(xmin+xmax)*n/2;cy=(ymin+ymax)*n/2
    candidates=[(ix,iy) for ix in range(math.floor(xmin*n),math.floor(xmax*n)+1) for iy in range(math.floor(ymin*n),math.floor(ymax*n)+1)]
    ox,oy=min(candidates,key=lambda v:((v[0]+.5-cx)**2+(v[1]+.5-cy)**2,v[0],v[1]))
    for px,py in xy:
     for v in [(px*n-ox)*8192,(py*n-oy)*8192]:
      self.assertGreaterEqual(v,-32);self.assertLessEqual(v,8224)
   self.assertAlmostEqual(area,(bound[2]-bound[0])*(bound[3]-bound[1]),places=5)
 def test_gutters_sample_the_same_world_pixels_as_neighbors(self):
  for role in ['overview','middle','detail','focus']:
   pages={tuple(e['tile']):e for e in self.m['entries'] if e['role']==role}
   images={key:Image.open(io.BytesIO(self.files[e['file']])).convert('RGBA') for key,e in pages.items()}
   for (z,x,y),e in pages.items():
    im=images[z,x,y];g=e['gutter'];w,h=im.size
    for key,left,rect in [((z,x+1,y),(w-2*g,0,w,h),(0,0,2*g,h)),
                          ((z,x,y+1),(0,h-2*g,w,h),(0,0,w,2*g))]:
     if key in images:
      overlap=ImageChops.difference(im.crop(left),images[key].crop(rect))
      # JPEG boundary blocks can differ slightly; a blank/stretched edge cannot.
      self.assertLess(max(ImageStat.Stat(overlap).mean),8,(e['file'],pages[key]['file']))
 def test_pixel_sampling_and_transparent_padding_follow_world_coordinates(self):
  focus_geo=json.loads((ASSETS/'illustrated-200m/source/georeference.json').read_bytes())
  self.assertEqual(self.m['focus']['mercatorBounds'],focus_geo['mercatorBounds'])
  self.assertEqual(self.m['focus']['historicalArtworkSha256'],digest((ASSETS/'illustrated-200m/source/artwork.png').read_bytes()))
  self.assertEqual(self.m['focus']['artworkSha256'],self.m['master']['artworkSha256'])
  self.assertEqual(self.m['focus']['sampling'],'same-master')
  errors=[]
  for e in self.m['entries']:
   source=self.atlas
   sx0,sy0,sx1,sy1=self.m['mercatorBounds']
   a,b,c,d=e['renderMercatorBounds'];actual=Image.open(io.BytesIO(self.files[e['file']])).convert('RGBA')
   # Independent world-space sample probes catch wrong tiles, orientation,
   # stale images and opaque padding without mirroring the exporter crop loop.
   radius=max(2,math.ceil((c-a)/(sx1-sx0)*source.width/e['width'])*2)
   for px,py in [(i*(e['width']-1)//6,j*(e['height']-1)//6) for i in range(7) for j in range(7)]:
    wx=a+(px+.5)/e['width']*(c-a);wy=d-(py+.5)/e['height']*(d-b)
    ix=(wx-sx0)/(sx1-sx0)*source.width;iy=(sy1-wy)/(sy1-sy0)*source.height
    pixel=actual.getpixel((px,py))
    if ix < -2 or iy < -2 or ix > source.width+2 or iy > source.height+2:
     self.assertEqual(pixel[3],0)
    elif radius < ix < source.width-radius and radius < iy < source.height-radius:
     self.assertEqual(pixel[3],255)
     # Compare a neighborhood for bicubic filtering/JPEG loss, not false
     # pixel identity across non-integer tile boundaries.
     ranges=source.crop((int(ix)-radius,int(iy)-radius,int(ix)+radius+1,int(iy)+radius+1)).getextrema()
     for ch in range(3):
      errors.append(max(0,ranges[ch][0]-pixel[ch],pixel[ch]-ranges[ch][1]))
  self.assertLess(sum(errors)/len(errors),4)
 def test_master_retains_original_painted_pixels_at_registered_extents(self):
  # Prevent a procedural replacement from silently changing the accepted art.
  # This checks source art placement, not surveyed geometry inside AI pixels.
  a,b,c,d=self.m['mercatorBounds'];w,h=self.m['atlasSize']
  focus=self.m['focus']['mercatorBounds'];errors=[];checked=0
  for source in self.m['master']['paintedSources']:
   x0,y0,x1,y1=source['mercatorBounds']
   rect=[round((x0-a)/(c-a)*w),round((d-y1)/(d-b)*h),round((x1-a)/(c-a)*w),round((d-y0)/(d-b)*h)]
   self.assertEqual(rect,source['destination'])
   original=Image.open(ASSETS/source['file']).convert('RGB')
   # Boundary repaints intentionally change pixels. Independently sample each
   # original's remaining interior, excluding recorded repaint envelopes.
   for u in [.11,.23,.35,.47,.59,.71,.83,.95]:
    for v in [.09,.21,.33,.45,.57,.69,.81,.93]:
     wx=x0+(x1-x0)*u;wy=y1-(y1-y0)*v
     if source['role']=='region' and focus[0]<=wx<=focus[2] and focus[1]<=wy<=focus[3]:continue
     px=round((wx-a)/(c-a)*w);py=round((d-wy)/(d-b)*h)
     if any(rx-4<=px<=rz+4 and ry-4<=py<=rw+4 for rx,ry,rz,rw in
            [r['masterCrop'] for r in self.m['master']['paintingRepairs']]+
            [r['crop'] for r in self.m['master']['paintedRetouches']]):continue
     sx=round(u*original.width);sy=round(v*original.height)
     ranges=original.crop((sx-2,sy-2,sx+3,sy+3)).getextrema()
     actual=self.atlas.getpixel((px,py));checked+=1
     errors.extend(max(0,lo-value,value-hi) for value,(lo,hi) in zip(actual,ranges))
  self.assertGreater(checked,250)
  self.assertLess(sum(errors)/len(errors),5)

class PaintedJoinAudit(unittest.TestCase):
 def test_whole_object_retouch_keeps_surroundings_and_complete_roof(self):
  from regional_art_stitch import retouch
  from PIL import ImageDraw
  original=Image.new('RGB',(100,100),(120,160,60))
  painting=Image.new('RGB',(200,200),(80,130,145))
  mask=Image.new('L',original.size);ImageDraw.Draw(mask).polygon([(12,12),(40,12),(90,90),(60,90)],fill=255)
  result=retouch(original,painting,mask)
  for y in range(100):
   for x in range(100):
    self.assertEqual(result.getpixel((x,y)),(80,130,145) if mask.getpixel((x,y)) else original.getpixel((x,y)))
  with self.assertRaises(ValueError):retouch(original,painting,Image.new('L',(10,10)))

 def test_repair_keeps_anchor_pixels_and_replaces_the_broken_center(self):
  from regional_art_stitch import join
  # A seam crossing differently sized crops must neither move the outer
  # registration anchors nor introduce holes/alpha into the shared master.
  for size in [(97,63),(63,97)]:
   for axis in ['vertical','horizontal']:
    old=Image.new('RGB',size,(90,110,60));new=Image.new('RGB',(101,99),(160,180,95))
    result=join(old,new,axis,True,True)
    self.assertEqual(result.size,size);self.assertEqual(result.mode,'RGB')
    self.assertEqual(result.getpixel((size[0]//2,size[1]//2)),(160,180,95))
    for xy in [(0,0),(size[0]-1,0),(0,size[1]-1),(size[0]-1,size[1]-1)]:
     self.assertEqual(result.getpixel(xy),old.getpixel(xy))
    self.assertEqual(result.tobytes(),join(old,new,axis,True,True).tobytes())
if __name__=='__main__':unittest.main()
