"""Assemble painted map originals on one georeferenced canvas, offline only.

This is image placement/packaging, never a vector or sprite map renderer. OSM
geometry belongs to the separate artwork guide, not to this painting pipeline.
Boundary edits must be edits of the artwork itself before runtime page export.
"""
from pathlib import Path
import hashlib, json
from PIL import Image
from regional_art_stitch import join,retouch

ASSETS=Path(__file__).resolve().parents[5]/'assets/regional-vector'
ROOT=ASSETS/'illustrated-region'
WIDTH=20000
Image.MAX_IMAGE_PIXELS=250_000_000

def digest(raw): return hashlib.sha256(raw).hexdigest()

def assemble():
    grid=json.loads((ROOT/'source/grid.json').read_bytes())
    assert digest((ASSETS/'source/seongsu-input.json').read_bytes())==grid['sourceSnapshotSha256']
    x0,y0,x1,y1=grid['mercatorBounds']
    height=round(WIDTH*(y1-y0)/(x1-x0))
    # Repair the completed regional paintings at their native pixel scale,
    # before a single resize to the shared master. No map feature is drawn here.
    panel_size=Image.open(ROOT/'source/panel-0-0.png').size
    native_size=(panel_size[0]*4,panel_size[1]*4)
    region=Image.new('RGB',native_size)
    def rect(bounds):
        a,b,c,d=bounds
        return [round((a-x0)/(x1-x0)*WIDTH),round((y1-d)/(y1-y0)*height),
                round((c-x0)/(x1-x0)*WIDTH),round((y1-b)/(y1-y0)*height)]
    sources=[]
    def register(path,bounds,role):
        raw=path.read_bytes();source=Image.open(path).convert('RGB')
        a,b,c,d=rect(bounds)
        sources.append({'file':str(path.relative_to(ASSETS)), 'sha256':digest(raw),
                        'size':list(source.size),'mercatorBounds':bounds,
                        'destination':[a,b,c,d],'role':role})
        return source,[a,b,c,d]
    for panel in grid['panels']:
        source,_=register(ROOT/f"source/{panel['id']}.png",panel['mercatorBounds'],'region')
        _,row,col=panel['id'].split('-')
        region.paste(source,(int(col)*panel_size[0],int(row)*panel_size[1]))
    repairs=[]
    def repair(image,stage):
        directory=ROOT/'source/repairs'
        for item in json.loads((directory/f'{stage}-plan.json').read_bytes()):
            a,b,c,d=item['crop'];name=item['id']
            before=image.crop((a,b,c,d))
            edited=Image.open(directory/f'{name}-painted.png')
            horizontal=item['axis']=='horizontal'
            image.paste(join(before,edited,item['axis'],
                a==0 if horizontal else b==0,
                c==image.width if horizontal else d==image.height),(a,b))
            provenance={}
            for suffix in ['input','guide','painted']:
                path=directory/f'{name}-{suffix}.png'
                provenance[suffix]={'file':str(path.relative_to(ASSETS)),'sha256':digest(path.read_bytes())}
            prompt=directory/f'{stage}-prompt.txt'
            repairs.append(dict(id=name,stage=stage,axis=item['axis'],crop=item['crop'],
                canvasSize=list(image.size),masterCrop=[round(a/image.width*WIDTH),round(b/image.height*height),
                    round(c/image.width*WIDTH),round(d/image.height*height)],
                files=provenance,prompt={'file':str(prompt.relative_to(ASSETS)),'sha256':digest(prompt.read_bytes())}))
    repair(region,'vertical')
    repair(region,'horizontal')
    repair(region,'junction')
    canvas=region.resize((WIDTH,height),Image.Resampling.LANCZOS)
    # Restore the accepted painting at its original real-world 200m extent.
    # It is composed once here; every LOD samples this same composition.
    focus=json.loads((ASSETS/'illustrated-200m/source/georeference.json').read_bytes())
    source,(a,b,c,d)=register(ASSETS/'illustrated-200m/source/artwork.png',focus['mercatorBounds'],'focus')
    canvas.paste(source.resize((c-a,d-b),Image.Resampling.LANCZOS),(a,b))
    repair(canvas,'focus-vertical')
    repair(canvas,'focus-horizontal')
    retouches=[]
    directory=ROOT/'source/landmarks'
    for item in json.loads((directory/'plan.json').read_bytes()):
        a,b,c,d=item['crop'];name=item['id']
        assert 0<=a<c<=canvas.width and 0<=b<d<=canvas.height
        canvas.paste(retouch(canvas.crop((a,b,c,d)),
            Image.open(directory/f'{name}-painted.png'),
            Image.open(directory/f'{name}-mask.png')),(a,b))
        files={}
        for suffix in ['input','guide','painted','mask']:
            path=directory/f'{name}-{suffix}.png'
            files[suffix]={'file':str(path.relative_to(ASSETS)),'sha256':digest(path.read_bytes())}
        prompt=directory/item['prompt']
        retouches.append(dict(item,files=files,
            prompt={'file':str(prompt.relative_to(ASSETS)),'sha256':digest(prompt.read_bytes())}))
    meta={'revision':'painted-artwork-stations-v3','method':'painted-image-composition',
          'size':list(canvas.size),'mercatorBounds':grid['mercatorBounds'],
          'sourceSnapshotSha256':grid['sourceSnapshotSha256'],
          'generatorSha256':digest(Path(__file__).read_bytes()),'paintedSources':sources,
          'stitcherSha256':digest(Path(__file__).with_name('regional_art_stitch.py').read_bytes()),
          'paintingRepairs':repairs,
          'paintedRetouches':retouches,
          'sampling':'All LODs sample this same composed painting; no vector fills, roof synthesis or canopy sprites.',
          'sourceDetail':'Canvas dimensions preserve the 200m source. Resampling regional originals does not create new detail.',
          'qualityStatus':'Original painted style retained; 20 boundary repairs, three station paintings and clipped-roof removal packaged before LOD slicing. Geographic crop registration is checked; individual AI-painted building pixels and station architecture are not surveyed geometry.'}
    return canvas,meta

if __name__=='__main__':
    image,meta=assemble()
    path=ROOT/'source/master-artwork.jpg'
    image.save(path,quality=90,subsampling=0,optimize=True)
    assert path.stat().st_size<100*1024**2
    meta['artworkSha256']=digest(path.read_bytes())
    (ROOT/'source/master.json').write_text(json.dumps(meta,indent=2)+'\n')
    print(f'Assembled {len(meta["paintedSources"])} painted originals; {image.width}x{image.height}; {path.stat().st_size:,} bytes.')
