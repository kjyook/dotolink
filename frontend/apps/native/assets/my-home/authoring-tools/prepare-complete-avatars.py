"""Author complete portraits from coherent Figma worn portraits, never body cutouts.

The authoring-only color masks change RGB, not geometry or alpha. No mask or
component of a character is shipped to or combined by the Native renderer.
"""
import sys, json, hashlib, math
from pathlib import Path
import cv2
import numpy as np
from PIL import Image, ImageDraw, ImageFilter

ROOT = Path(sys.argv[1]).resolve()
OUT = ROOT / 'authoring' / 'complete-avatars'
OUT.mkdir(parents=True, exist_ok=True)
MASTERS = ROOT / 'authoring' / 'complete-masters'
PALETTES = {
 'acorn': ('#d28a65', '#ad624d'),
 'chestnut': ('#a96139', '#813c29'),
 'milk-cream': ('#fffbed', '#eee0c6'),
 'black-sesame': ('#60606a', '#888590'),
 'cookie-patches': ('#faf4dc', '#eedfbf'),
 'honey-butter': ('#ffe27f', '#e9ad46'),
 'strawberry-milk': ('#f6a4b9', '#d66d91'),
 'mint-choco': ('#b7e8b2', '#99c99c'),
 'blueberry': ('#a698df', '#7969b9'),
 'matcha-forest': ('#a7b980', '#7b8e59'),
 'autumn-maple': ('#e56b36', '#a1442d'),
 'starry-night': ('#41629f', '#8183bb'),
}
CONFIG = {
 'none': {'tail':(407,171,937,929), 'head':(310,390), 'seeds':[(750,400),(350,400),(220,800),(240,910),(470,850)]},
 'moonlight-pajamas': {'tail':(430,250,943,927), 'head':(300,410), 'seeds':[(800,360),(350,420),(205,858),(225,920),(497,900)]},
 'honey-bear': {'tail':(432,168,945,942), 'head':(275,455), 'seeds':[(800,400),(320,480),(210,920),(445,925)]},
 'cloud-bunny': {'tail':(432,196,937,935), 'head':(320,490), 'seeds':[(800,400),(350,490),(240,900),(445,925)]},
}

def rgb(h): return np.array(tuple(bytes.fromhex(h.removeprefix('#'))), float)
def smooth(v):
 v=np.clip(v,0,1)
 return v*v*(3-2*v)

def cubic(points):
 p=np.array(points,float)
 return [tuple((1-t)**3*p[0]+3*(1-t)**2*t*p[1]+3*(1-t)*t*t*p[2]+t**3*p[3]) for t in np.linspace(0,1,32)]

def draw_patterns(body, cfg, region, head_region, tail_region):
 im=Image.new('RGBA',(1024,1024));d=ImageDraw.Draw(im)
 x,y,x1,y1=cfg['tail'];w=x1-x;h=y1-y
 def pt(u,v):return(x+u*w,y+v*h)
 def ellipse(box,color): d.ellipse([pt(box[0],box[1]),pt(box[2],box[3])],fill=color)
 def poly(points,color): d.polygon([pt(u,v) for u,v in points],fill=color)
 def curve(points,color):
  d.polygon([pt(u,v) for u,v in cubic(points)],fill=color)
 hx,hy=cfg['head']
 if body in ['chestnut','honey-butter','black-sesame']:
  color={'chestnut':'#f6d599','honey-butter':'#eeb552','black-sesame':'#bdbcc1'}[body]
  offsets=[(-40,-6,11,21),(0,-14,12,25),(40,-5,10,21)] if body!='black-sesame' else [(-32,-1,11,17),(12,-12,12,21)]
  for ox,oy,rx,ry in offsets:d.ellipse((hx+ox-rx,hy+oy-ry,hx+ox+rx,hy+oy+ry),fill=color)
 if body=='cookie-patches':
  # Broad soft cookie patches, clipped to fur; clothing and linework are fixed.
  head=cubic([(70,hy-200),(hx+160,hy-175),(hx+95,hy-10),(hx-25,hy+12)])
  head+=cubic([(hx-25,hy+12),(hx-90,hy+55),(hx-20,hy+90),(50,hy+105)])
  d.polygon(head+[(0,0),(0,hy-200)],fill='#94624c')
  wave=[(0.60,-0.1),(1.1,-0.1),(1.1,0.77)]+cubic([(1.1,0.77),(0.27,0.69),(0.44,0.50),(0.73,0.37)])+cubic([(0.73,0.37),(0.90,0.27),(0.54,0.25),(0.60,-0.1)])
 head_im=im.copy(); im=Image.new('RGBA',(1024,1024)); d=ImageDraw.Draw(im)
 if body=='cookie-patches':
  poly(wave,'#926048')
 if body in ['honey-butter','mint-choco']:
  color='#b78044' if body=='honey-butter' else '#765245'
  wave=[(0.44,-.1),(1.1,-.1),(1.1,.43)]+cubic([(1.1,.43),(.58,.41),(.81,.22),(.63,.18)])+cubic([(.63,.18),(.32,.12),(.46,.04),(.44,-.1)])
  poly(wave,color)
  if body=='mint-choco':
   for u,v,r in [(.60,.28,.037),(.72,.35,.032),(.81,.42,.026)]:
    # Round spots use a physical radius, not a stretched UV circle.
    cx,cy=pt(u,v); rr=r*w;d.ellipse((cx-rr,cy-rr,cx+rr,cy+rr),fill=color)
 if body=='strawberry-milk':
  cx,cy=pt(.73,.29);scale=2.0
  points=[]
  for a in np.linspace(0,2*math.pi,120):
   points.append((cx+scale*16*math.sin(a)**3,cy-scale*(13*math.cos(a)-5*math.cos(2*a)-2*math.cos(3*a)-math.cos(4*a))))
  d.polygon(points,fill='#ce557d')
 if body=='blueberry':
  points=[(-.1,-.1),(1.1,-.1),(1.1,.40)]+cubic([(1.1,.40),(.78,.43),(.86,.27),(.62,.29)])+cubic([(.62,.29),(.39,.34),(.40,.18),(-.1,.20)])
  poly(points,'#fcf6df')
 if body=='matcha-forest':
  for start,tip,width in [((.43,.33),(.49,.04),.07),((.49,.36),(.78,.17),.075),((.57,.40),(.92,.35),.075)]:
   a=np.array(start);b=np.array(tip);v=b-a;n=np.array([-v[1],v[0]]);n=n/np.linalg.norm(n)*width
   pts=cubic([a,a+v*.2+n,a+v*.8+n,b])+cubic([b,a+v*.8-n,a+v*.2-n,a])
   poly(pts,'#e3edb0')
 if body=='autumn-maple':
  for v in [.02,.145,.27]:
   pts=cubic([(.34,v+.18),(.52,v-.015),(.78,v-.07),(1.03,v-.08)])
   pts+=cubic([(1.03,v-.08),(.72,v+.015),(.58,v+.09),(.34,v+.18)])
   poly(pts,'#ffd181')
 if body=='starry-night':
  moon=Image.new('L',(1024,1024));md=ImageDraw.Draw(moon);cx,cy=pt(.62,.24);r=55
  md.ellipse((cx-r,cy-r,cx+r,cy+r),fill=255)
  md.ellipse((cx-10,cy-r-15,cx+90,cy+r-25),fill=0)
  moonrgba=Image.new('RGBA',(1024,1024),'#ffe398');moonrgba.putalpha(moon);im.alpha_composite(moonrgba);d=ImageDraw.Draw(im)
  for u,v,r in [(.80,.17,19),(.85,.32,16),(.63,.39,16)]:
   cx,cy=pt(u,v);d.polygon([(cx,cy-r),(cx+r*.30,cy-r*.26),(cx+r*.64,cy),(cx+r*.25,cy+r*.26),(cx,cy+r),(cx-r*.25,cy+r*.26),(cx-r*.64,cy),(cx-r*.30,cy-r*.26)],fill='#ffe398')
 p=np.array(im).astype(float);p[:,:,3]*=tail_region
 head=np.array(head_im).astype(float);head[:,:,3]*=head_region
 q=Image.fromarray(np.uint8(np.clip(p,0,255)));q.alpha_composite(Image.fromarray(np.uint8(np.clip(head,0,255))))
 return np.array(q).astype(float)

records=[]
for outfit,cfg in CONFIG.items():
 path=MASTERS/f'{outfit}.png'
 master=Image.open(path).convert('RGBA');a=np.array(master);colors=a[:,:,:3].astype(float)
 r,g,b=colors.transpose(2,0,1)
 seed_mask=((r>g*1.18)&(g>b*1.08)&(r>100)&(b>40)&(r-g>25)&(g-b>12)&(a[:,:,3]>200)).astype('uint8')
 _,labels,stats,_=cv2.connectedComponentsWithStats(seed_mask,8)
 selected=set(int(labels[y,x]) for x,y in cfg['seeds']);assert 0 not in selected,(outfit,selected)
 solid=np.isin(labels,list(selected)).astype('uint8')
 # Estimate color coverage against the original cream/ink without touching
 # geometric alpha. Nearest interior fur avoids unstable four-color transforms.
 def grown(label): return cv2.dilate((labels==label).astype('uint8'),np.ones((11,11),np.uint8)).astype(float)
 region=cv2.dilate(solid,np.ones((11,11),np.uint8)).astype(float)
 tail_label=int(labels[cfg['seeds'][0][1],cfg['seeds'][0][0]])
 head_label=int(labels[cfg['seeds'][1][1],cfg['seeds'][1][0]])
 interior=cv2.erode(solid,np.ones((7,7),np.uint8))
 fur=colors[(labels==tail_label)&(interior>0)]
 lo,hi=np.percentile(fur[:,0],[10,85])
 dark=np.median(fur[fur[:,0]<=lo],axis=0)
 light=np.median(fur[fur[:,0]>=hi],axis=0)
 cream=np.median(colors[655:666,305:316].reshape(-1,3),axis=0)
 ink=np.median(colors[(r<60)&(g<40)&(b<60)&(a[:,:,3]>250)],axis=0)
 _,nearest=cv2.distanceTransformWithLabels((1-interior).astype('uint8'),cv2.DIST_L2,5,labelType=cv2.DIST_LABEL_PIXEL)
 lookup=np.zeros((nearest.max()+1,3));lookup[nearest[interior>0]]=colors[interior>0]
 foreground=lookup[nearest]
 candidates=[]
 for background in [cream,ink]:
  direction=foreground-background
  weight=np.clip(np.sum((colors-background)*direction,axis=2)/np.maximum(np.sum(direction*direction,axis=2),1),0,1)
  residual=np.sum((colors-(background+direction*weight[:,:,None]))**2,axis=2)
  candidates.append((weight,residual))
 coverage=np.where(candidates[0][1]<candidates[1][1],candidates[0][0],candidates[1][0])
 coverage[interior>0]=1
 coverage*=region
 coverage[r<80]=0
 foreground[interior>0]=colors[interior>0]
 direction=light-dark
 tone=np.clip(np.sum((foreground-dark)*direction,axis=2)/np.sum(direction*direction),0,1)[:,:,None]
 tail_region=grown(tail_label)*coverage;head_region=grown(head_label)*coverage
 for body,(main,shadow) in PALETTES.items():
  mapped=rgb(shadow)[None,None,:]*(1-tone)+rgb(main)[None,None,:]*tone
  normal=rgb(main)[None,None,:]*(0.96+0.04*tone)
  mapped=np.where(grown(tail_label)[:,:,None]>0,mapped,normal)
  target=colors+(mapped-foreground)*coverage[:,:,None]
  patterns=draw_patterns(body,cfg,region,head_region,tail_region)
  weight=patterns[:,:,3:]/255
  target=target*(1-weight)+patterns[:,:,:3]*weight
  result=a.copy();result[:,:,:3]=np.uint8(np.clip(target,0,255).round())
  result[a[:,:,3]==0,:3]=0
  assert np.array_equal(result[:,:,3],a[:,:,3])
  filename=f'avatar.{body}.{outfit}.png'
  Image.fromarray(result).save(OUT/filename)
  records.append({'bodyId':'body.'+body,'outfitId':None if outfit=='none' else 'outfit.'+outfit,'file':'authoring/complete-avatars/'+filename,'master':'authoring/complete-masters/'+path.name,'masterSha256':hashlib.sha256(path.read_bytes()).hexdigest(),'sha256':hashlib.sha256((OUT/filename).read_bytes()).hexdigest(),'method':'Complete Figma portrait; authoring-only RGB palette/pattern treatment. Original alpha and coherent contour preserved; no body/outfit assembly.'})
(ROOT/'authoring/complete-avatars/index.json').write_text(json.dumps(records,ensure_ascii=False,indent=2)+'\n')
print(json.dumps({'completePortraits':len(records),'output':str(OUT)}))
