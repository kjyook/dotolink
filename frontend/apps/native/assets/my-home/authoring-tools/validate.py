"""Read-only complete-avatar and room payload validation; no network calls."""
from pathlib import Path
from PIL import Image
import hashlib,json,sys,collections,struct
root=Path(sys.argv[1]) if len(sys.argv)>1 else Path(__file__).resolve().parent.parent
m=json.loads((root/'manifest.json').read_text());p=json.loads((root/'provenance.json').read_text())
files={f['path']:f for f in p['files']};expected=set();hashes={};errors=[]
def check(ok,msg):
 if not ok:errors.append(msg)
def digest(data):return hashlib.sha256(data).hexdigest()
def chunks(data):
 out=[];offset=12
 while offset+8<=len(data):
  out.append(data[offset:offset+4]);size=struct.unpack('<I',data[offset+4:offset+8])[0];offset+=8+size+(size%2)
 return out
check(m['avatarRendering']=='complete-image','Wrong rendering mode')
for id,asset in m['layers'].items():
 densities=[1] if asset['space']=='thumbnail' else [1,2]
 check([x['scale'] for x in asset['files']]==densities,'Missing density metadata: '+id)
 for d in asset['files']:
  scale=d['scale'];path=d['file'];expected.add(path);entry=files.get(path)
  if entry is None:errors.append('Missing provenance: '+path);continue
  file=root/path
  if not file.is_file():errors.append('Missing file: '+path);continue
  data=file.read_bytes();sha=digest(data);im=Image.open(file).convert('RGBA')
  check(len(data)==entry['bytes'] and sha==entry['sha256']==d['sha256'],'Digest/bytes mismatch: '+path)
  check(im.size==(asset['width']*scale,asset['height']*scale),'Dimensions: '+path)
  check(im.size==(entry['width'],entry['height']),'Provenance dimensions: '+path)
  lo,hi=im.getchannel('A').getextrema();check(lo==0 and hi>200,'Missing transparency or empty image: '+path)
  check(list((lo,hi))==entry['alphaRange'],'Alpha metadata: '+path)
  check(im.getchannel('A').getbbox() is not None,'Empty asset: '+path)
  tags=chunks(data)
  check(data[:4]==b'RIFF' and data[8:12]==b'WEBP','Expected WebP: '+path)
  if asset['space']=='avatar':
   check(entry['encoding']=='webp-q95-lossless-alpha' and b'VP8 ' in tags and b'ALPH' in tags,'Expected q95 alpha WebP: '+path)
   authoring=root/entry['authoringFile'];check(digest(authoring.read_bytes())==entry['authoringSha256'],'Stale complete source: '+path)
   original=Image.open(authoring).convert('RGBA')
   if original.size!=im.size:original=original.resize(im.size,Image.Resampling.LANCZOS)
   check(original.getchannel('A').tobytes()==im.getchannel('A').tobytes(),'Alpha changed during encoding: '+path)
   check(digest(im.getchannel('A').tobytes())==entry['alphaSha256'],'Alpha digest: '+path)
   box=im.getchannel('A').point(lambda a:255 if a>128 else 0).getbbox()
   check(box is not None and box[0]>0 and box[1]>0 and box[2]<im.width and box[3]<im.height,'Avatar clipped at canvas edge: '+path)
  else:check(entry['encoding']=='webp-lossless' and b'VP8L' in tags,'Expected lossless room/thumbnail: '+path)
  check(sha not in hashes,'Duplicate image hash: '+path+' / '+hashes.get(sha,''));hashes[sha]=path
 check(len(asset['origin'])==2 and len(asset['pivot'])==2,'Missing geometry: '+id)
 check(0<=asset['pivot'][0]<=asset['width'] and 0<=asset['pivot'][1]<=asset['height'],'Pivot outside canvas: '+id)
 if asset['space']!='avatar':check(asset['itemId'] in m['items'],'Unknown item for asset: '+id)
for id,item in m['items'].items():
 for asset in item['layers']+[item['thumbnail']]:check(asset in m['layers'],'Missing item asset: '+id)
 if item['category'] in ['BODY','OUTFIT']:check(item['layers']==[],'Legacy body/outfit layer: '+id)
 check(any(x['itemId']==id for x in p['items']),'Missing item provenance: '+id)
check(collections.Counter(i['category'] for i in m['items'].values())=={'BODY':12,'OUTFIT':3,'FURNITURE':6,'THEME':3},'Catalog cardinality')
check(len(m['avatars'])==len(set(m['avatars'].values()))==48,'Duplicate/missing avatar mapping')
check(len([x for x in m['layers'].values() if x['space']=='avatar'])==48,'Orphan/extra avatar assets')
for pair,id in m['avatars'].items():
 body,outfit=pair.split('|');a=m['layers'][id]
 check((a['bodyId'],a['outfitId'])==(body,None if outfit=='-' else outfit),'Incorrect pair mapping: '+pair)
check(set(files)==expected,'Orphan/missing file metadata')
actual={str(x.relative_to(root)) for folder in ['runtime','thumbnails'] for x in (root/folder).glob('*') if x.is_file()}
check(actual==expected,'Orphan/missing runtime files')
payload=sum(f['bytes'] for f in files.values());check(payload==p['payloadBytes'],'Payload metadata');check(payload<=25*1024*1024,'25 MiB image budget exceeded')
check(p['encoder']['avatar']=={'quality':95,'method':6,'alpha_quality':100},'Encoding recipe differs')
cases=json.loads((root/'review/cases.json').read_text());check(len(cases)==48,'Missing visual cases')
coverage=json.loads((root/'review/coverage.json').read_text());check((coverage['total'],coverage['allowed'],coverage['retiredItemsRejected'])==(48,48,21),'Wrong policy coverage')
rendered=json.loads((root/'review/rendered-index.json').read_text());outputs={x['id']:x for x in rendered['images']}
check(len(outputs)==48 and len(rendered['images'])==48,'Duplicate/missing output')
check(len({c['key'] for c in cases})==48,'Duplicate visual selection')
check({c['key'] for c in cases}==set(m['avatars']),'Visual mapping coverage differs')
for c in cases:
 check(len(c['layers'])==1,'Avatar must be one complete image: '+c['id'])
 check(c['assetId']==m['avatars'][c['key']],'Wrong visual asset: '+c['id'])
 a=m['layers'][c['assetId']]
 check(c['image']=='../'+a['file'] and c['image2x']=='../'+a['files'][1]['file'],'Gallery must use actual runtime files: '+c['id'])
 check(c['densities']==a['files'],'Stale gallery densities: '+c['id'])
 for layer in c['layers']:
  check(layer['file']==a['file'] and layer['sha256']==files[layer['file']]['sha256'],'Stale visual input: '+c['id'])
 output=outputs.get(c['id']);check(output is not None,'Missing output index: '+c['id'])
 if output:
  f=root/'review'/output['file'];check(output['file']==c['image'] and f.is_file(),'Missing complete image: '+c['id'])
  if f.is_file():check(digest(f.read_bytes())==output['sha256'] and f.stat().st_size==output['bytes'],'Wrong image digest: '+c['id'])
check(len(rendered['contactSheets'])==12,'Contact sheet coverage')
for path in rendered['contactSheets']:check((root/'review'/path).is_file(),'Missing contact sheet: '+path)
print(json.dumps({'result':'FAIL' if errors else 'PASS','items':len(m['items']),'avatars':len(m['avatars']),'files':len(files),'payloadBytes':payload,'payloadMiB':round(payload/1048576,2),'visualCases':len(cases),'maxSceneLayers':7,'errors':errors},ensure_ascii=False,indent=2))
sys.exit(1 if errors else 0)
