"""Export complete avatars and unchanged room assets into a separate candidate.

Usage: python build-candidate.py ASSET_ROOT OUTPUT_DIR
Reads the 48 coherent, color-authored complete PNGs. Never assembles a character.
"""
import sys,json,hashlib,shutil
from pathlib import Path
import PIL
from PIL import Image,features

R=Path(sys.argv[1]).resolve();O=Path(sys.argv[2]).resolve()
assert R!=O
for d in ['runtime','thumbnails']:(O/d).mkdir(parents=True,exist_ok=True)
previous=json.loads((R/'manifest.json').read_text())
old_prov=json.loads((R/'provenance.json').read_text())
old_items={x['itemId']:x for x in old_prov['items']}
portraits=json.loads((R/'authoring/complete-avatars/index.json').read_text())
by_pair={(p['bodyId'],p['outfitId']):p for p in portraits}
assert len(portraits)==len(by_pair)==48
items={};layers={};avatars={};files=[];sources=[];avatar_sources=[]
def digest(p):return hashlib.sha256(p.read_bytes()).hexdigest()
def inspect(path,encoding,source=None):
 p=O/path;im=Image.open(p).convert('RGBA')
 result={'path':path,'bytes':p.stat().st_size,'sha256':digest(p),'width':im.width,'height':im.height,'alphaRange':list(im.getchannel('A').getextrema()),'encoding':encoding}
 if source:result.update(source)
 files.append(result);return result
def save(im,path,avatar=False):
 if avatar:im.save(O/path,format='WEBP',quality=95,method=6,alpha_quality=100)
 else:im.save(O/path,format='WEBP',lossless=True,method=6)
 # Comparing decoded alpha catches encoder options that silently lose alpha.
 assert Image.open(O/path).convert('RGBA').getchannel('A').tobytes()==im.getchannel('A').tobytes(),path
 return inspect(path,'webp-q95-lossless-alpha' if avatar else 'webp-lossless',{'alphaSha256':hashlib.sha256(im.getchannel('A').tobytes()).hexdigest()})
def layer_meta(id,space,width,height,anchor,order,item=None,body=None,outfit=None):
 return {'itemId':item,'bodyId':body,'outfitId':outfit,'space':space,'file':f'{"thumbnails" if space=="thumbnail" else "runtime"}/{id.removesuffix(".thumbnail") if space=="thumbnail" else id}.webp','width':width,'height':height,'origin':[0,0],'pivot':[width//2,484 if space=='avatar' else height//2],'anchor':anchor,'order':order,'files':[]}
def density(meta,entry,scale):
 meta['files'].append({'scale':scale,'file':entry['path'],'sha256':entry['sha256']})
for id,item in previous['items'].items():
 category=item['category'];cat={k:item[k] for k in ['id','category','slot','name']}
 items[id]={**cat,'thumbnail':id+'.thumbnail','layers':[id] if category in ['THEME','FURNITURE'] else []}
 if category in ['THEME','FURNITURE']:
  old=previous['layers'][id]
  meta=layer_meta(id,'room',old['width'],old['height'],old['anchor'],old['order'],item=id)
  meta['pivot']=old['pivot']
  for scale in [1,2]:
   path=meta['file'].replace('.webp','@2x.webp') if scale==2 else meta['file']
   shutil.copyfile(R/path,O/path);density(meta,inspect(path,'webp-lossless'),scale)
  layers[id]=meta
 thumb=layer_meta(id+'.thumbnail','thumbnail',128,128,item['slot'],0,item=id)
 if category=='BODY':
  portrait=by_pair[(id,None)];im=Image.open(R/portrait['file']).convert('RGBA');im.thumbnail((116,116),Image.Resampling.LANCZOS)
  tile=Image.new('RGBA',(128,128));tile.alpha_composite(im,((128-im.width)//2,(128-im.height)//2))
  entry=save(tile,thumb['file'])
 else:
  shutil.copyfile(R/thumb['file'],O/thumb['file']);entry=inspect(thumb['file'],'webp-lossless')
 density(thumb,entry,1);layers[id+'.thumbnail']=thumb
 prior=old_items[id]
 sources.append({**prior,'reviewStatus':'PENDING','method':('Complete portrait palette identity and thumbnail; no body/ear/neck runtime layers.' if category=='BODY' else 'Whole Figma worn portrait used as complete outfit master; standalone reference used for product thumbnail. No runtime clothing overlay.' if category=='OUTFIT' else prior['method'])})
bodies=[i for i,x in items.items() if x['category']=='BODY']
outfits=[None]+[i for i,x in items.items() if x['category']=='OUTFIT']
for body in bodies:
 for outfit in outfits:
  p=by_pair[(body,outfit)];source=R/p['file'];assert digest(source)==p['sha256']
  master=R/p['master'];assert digest(master)==p['masterSha256']
  id='avatar.'+body.removeprefix('body.')+'.'+(outfit.removeprefix('outfit.') if outfit else 'none')
  pair=body+'|'+(outfit or '-')
  avatars[pair]=id
  meta=layer_meta(id,'avatar',512,512,'avatar',0,body=body,outfit=outfit)
  im=Image.open(source).convert('RGBA');assert im.size==(1024,1024)
  for scale in [1,2]:
   frame=im if scale==2 else im.resize((512,512),Image.Resampling.LANCZOS)
   path=meta['file'].replace('.webp','@2x.webp') if scale==2 else meta['file']
   entry=save(frame,path,True);entry.update({'authoringFile':p['file'],'authoringSha256':p['sha256']});density(meta,entry,scale)
  layers[id]=meta
  avatar_sources.append({**p,'assetId':id,'reviewStatus':'PENDING'})
manifest={'catalogVersion':'my-home-v1','artworkStatus':'AWAITING_VISUAL_ACCEPTANCE','avatarRendering':'complete-image','avatarCanvas':[512,512],'roomCanvas':[1024,768],'maxLayers':24,'roomSlots':previous['roomSlots'],'roomAvatarRect':previous['roomAvatarRect'],'items':items,'avatars':avatars,'layers':layers}
provenance={'catalogVersion':'my-home-v1','status':'AWAITING_VISUAL_ACCEPTANCE','runtimeReady':False,'sourceApproval':old_prov['sourceApproval'],'encoder':{'pillow':PIL.__version__,'libwebp':features.version('webp'),'avatar':{'quality':95,'method':6,'alpha_quality':100},'roomAndThumbnail':{'lossless':True}},'items':sources,'avatars':avatar_sources,'files':files,'payloadBytes':sum(f['bytes'] for f in files)}
for name,data in [('manifest',manifest),('provenance',provenance)]: (O/f'{name}.json').write_text(json.dumps(data,ensure_ascii=False,indent=2)+'\n')
expected={f['path'] for f in files}
for d in ['runtime','thumbnails']:
 for f in (O/d).glob('*.webp'):
  if str(f.relative_to(O)) not in expected:f.unlink()
assert provenance['payloadBytes']<=25*1048576
print(json.dumps({'items':len(items),'avatars':len(avatars),'files':len(files),'bytes':provenance['payloadBytes'],'MiB':round(provenance['payloadBytes']/1048576,2)}))
