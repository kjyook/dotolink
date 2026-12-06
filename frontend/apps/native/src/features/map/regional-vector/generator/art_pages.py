"""Package fixed artwork; no AI or network. Pillow 12.3.0.
Every detail pixel is retained without rescaling; the four pages reassemble exactly.
Coordinates divide in EPSG:3857, not by geographic latitude averages.
"""
from pathlib import Path
import hashlib, json, math, io
from PIL import Image
ASSETS = Path(__file__).resolve().parents[5] / 'assets/regional-vector'
ROOT = ASSETS / 'illustrated-200m'
R = 6378137.

def digest(raw): return hashlib.sha256(raw).hexdigest()
def encode(value): return (json.dumps(value, indent=2, ensure_ascii=False)+'\n').encode()
def ll(x,y): return [math.degrees(x/R),math.degrees(2*math.atan(math.exp(y/R))-math.pi/2)]
def export():
    art=(ROOT/'source/artwork.png').read_bytes()
    guide=(ROOT/'source/guide.png').read_bytes()
    geo=json.loads((ROOT/'source/georeference.json').read_bytes())
    source=(ASSETS/'source/seongsu-input.json').read_bytes()
    assert digest(source)==geo['sourceSnapshotSha256']
    original=Image.open(io.BytesIO(art)).convert('RGB'); w,h=original.size
    assert w==h and w%2==0 and 2<=w<=2048
    x0,y0,x1,y1=geo['mercatorBounds']
    def corners(rect):
        left,top,right,bottom=rect
        return [ll(x0+(x1-x0)*x/w,y1-(y1-y0)*y/h)
                for x,y in [(left,top),(right,top),(right,bottom),(left,bottom)]]
    entries=[]; files={}
    for name,rect,size in [('overview',[0,0,w,h],512)]+[
        (f'detail-{row}-{col}',[col*w//2,row*h//2,(col+1)*w//2,(row+1)*h//2],None)
        for row in range(2) for col in range(2)]:
        page=original.crop(rect)
        if size:page.thumbnail((size,size),Image.Resampling.LANCZOS)
        output=io.BytesIO();page.save(output,format='PNG',optimize=False)
        raw=output.getvalue();filename=name+'.png';files[filename]=raw
        entries.append(dict(id='dotolink-art-200m-'+name,file=filename,role='overview' if size else 'detail',
            crop=rect,width=page.width,height=page.height,encodedBytes=len(raw),sha256=digest(raw),corners=corners(rect)))
    manifest=dict(revision='dotolink-seoul-forest-art-200m-v1',center=geo['center'],
        groundWidthMeters=200,groundHeightMeters=200,bounds=geo['bounds'],mercatorBounds=geo['mercatorBounds'],
        sourceSnapshotSha256=digest(source),guideSha256=digest(guide),artworkSha256=digest(art),
        exporterSha256=digest(Path(__file__).read_bytes()),artworkSize=[w,h],entries=entries)
    assert sum(e['encodedBytes'] for e in entries)<=12*1024**2
    assert sum(e['width']*e['height']*4 for e in entries)<=20*1024**2
    files['manifest.json']=encode(manifest)
    return files
if __name__=='__main__':
    for name,raw in export().items():(ROOT/name).write_bytes(raw)
    print('Exported fixed 200m artwork: overview + four exact detail pages.')
