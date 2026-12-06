"""Export local raster LODs from fixed georeferenced artwork, without network.

Pillow 12.3.0. This packages one composed painted master, never vector/sprite art.
The accepted 200m painting is placed once in that master at its original extent.
"""
from pathlib import Path
import hashlib, io, json, math
from PIL import Image
Image.MAX_IMAGE_PIXELS=250_000_000  # bounded offline composition; never imported at runtime

ASSETS=Path(__file__).resolve().parents[5]/'assets/regional-vector'
ROOT=ASSETS/'illustrated-region'
R=6378137.
def digest(raw): return hashlib.sha256(raw).hexdigest()
def encode(value): return (json.dumps(value,indent=2,ensure_ascii=False)+'\n').encode()
def ll(x,y): return [math.degrees(x/R),math.degrees(2*math.atan(math.exp(y/R))-math.pi/2)]
def export():
    grid=json.loads((ROOT/'source/grid.json').read_bytes())
    snapshot=(ASSETS/'source/seongsu-input.json').read_bytes()
    assert digest(snapshot)==grid['sourceSnapshotSha256']
    provenance=[]
    for panel in grid['panels']:
        name=panel['id'];raw=(ROOT/f'source/{name}.png').read_bytes()
        im=Image.open(io.BytesIO(raw))
        provenance.append(dict(id=name,artworkSha256=digest(raw),size=list(im.size),
            guideSha256=digest((ROOT/f'source/{name}-guide.png').read_bytes()),
            mercatorBounds=panel['mercatorBounds'],bounds=panel['bounds']))
    master=json.loads((ROOT/'source/master.json').read_bytes())
    master_raw=(ROOT/'source/master-artwork.jpg').read_bytes()
    assert master['artworkSha256']==digest(master_raw)
    assert master['sourceSnapshotSha256']==digest(snapshot)
    assert master['mercatorBounds']==grid['mercatorBounds']
    assert master['generatorSha256']==digest(Path(__file__).with_name('regional_art_master.py').read_bytes())
    assert master['stitcherSha256']==digest(Path(__file__).with_name('regional_art_stitch.py').read_bytes())
    for repair in [*master['paintingRepairs'],*master['paintedRetouches']]:
        for source in [*repair['files'].values(),repair['prompt']]:
            assert source['sha256']==digest((ASSETS/source['file']).read_bytes())
    atlas=Image.open(io.BytesIO(master_raw)).convert('RGB')
    assert list(atlas.size)==master['size']
    w,h=atlas.size;x0,y0,x1,y1=grid['mercatorBounds']
    focus_geo=json.loads((ASSETS/'illustrated-200m/source/georeference.json').read_bytes())
    focus_raw=(ASSETS/'illustrated-200m/source/artwork.png').read_bytes()
    fx0,fy0,fx1,fy1=focus_geo['mercatorBounds']
    focus_crop=[round((fx0-x0)/(x1-x0)*w),round((y1-fy1)/(y1-y0)*h),
                round((fx1-x0)/(x1-x0)*w),round((y1-fy0)/(y1-y0)*h)]
    # Native image quads crossing the renderer's tile boundary were visibly
    # incomplete on iOS. Every runtime page now has a complete Mercator tile
    # extent plus a small sampling gutter. Logical coverage stays tile-aligned;
    # only the draw envelope overlaps neighbors to hide subpixel hairlines.
    entries=[];files={};world=math.pi*R
    def tiles(role,z,size,image,world_bounds,selection_bounds=None):
        bx0,by0,bx1,by1=world_bounds;step=2*world/2**z
        cx0,cy0,cx1,cy1=selection_bounds or world_bounds
        ix0=math.floor((cx0+world)/step);ix1=math.ceil((cx1+world)/step)
        iy0=math.floor((world-cy1)/step);iy1=math.ceil((world-cy0)/step)
        source=image.convert('RGBA')
        for row in range(iy0,iy1):
            for col in range(ix0,ix1):
                tx0=-world+col*step;tx1=-world+(col+1)*step
                ty1=world-row*step;ty0=world-(row+1)*step
                gutter=4 if role=='focus' else 2
                margin=step*gutter/size
                draw=[tx0-margin,ty0-margin,tx1+margin,ty1+margin]
                dx0,dy0,dx1,dy1=draw
                crop=[(dx0-bx0)/(bx1-bx0)*image.width,(by1-dy1)/(by1-by0)*image.height,
                      (dx1-bx0)/(bx1-bx0)*image.width,(by1-dy0)/(by1-by0)*image.height]
                page=source.transform((size+2*gutter,size+2*gutter),Image.Transform.EXTENT,crop,Image.Resampling.BICUBIC)
                opaque=page.getchannel('A').getextrema()==(255,255)
                fmt='JPEG' if opaque and role!='focus' else 'PNG'
                out=io.BytesIO()
                if fmt=='JPEG':page.convert('RGB').save(out,format=fmt,quality=93,subsampling=0,optimize=False)
                else:page.save(out,format=fmt,optimize=False)
                name=f'{role}-{z}-{col}-{row}';filename=name+('.jpg' if fmt=='JPEG' else '.png')
                raw=out.getvalue();files[filename]=raw
                cs=[ll(dx0,dy1),ll(dx1,dy1),ll(dx1,dy0),ll(dx0,dy0)]
                logical=[ll(tx0,ty1),ll(tx1,ty1),ll(tx1,ty0),ll(tx0,ty0)]
                content=[max(tx0,cx0),max(ty0,cy0),min(tx1,cx1),min(ty1,cy1)]
                sw=ll(content[0],content[1]);ne=ll(content[2],content[3])
                entries.append(dict(id='dotolink-art-region-'+name,file=filename,role=role,
                    tile=[z,col,row],crop=crop,width=page.width,height=page.height,gutter=gutter,encodedBytes=len(raw),sha256=digest(raw),
                    corners=cs,logicalCorners=logical,bounds=[*sw,*ne],mercatorBounds=[tx0,ty0,tx1,ty1],renderMercatorBounds=draw,contentMercatorBounds=content))
    tiles('overview',14,768,atlas,grid['mercatorBounds'])
    tiles('middle',15,1024,atlas,grid['mercatorBounds'])
    tiles('detail',16,1024,atlas,grid['mercatorBounds'])
    tiles('focus',18,760,atlas,grid['mercatorBounds'],focus_geo['mercatorBounds'])
    assert all(e['width']<=2048 and e['height']<=2048 for e in entries)
    assert sum(e['encodedBytes'] for e in entries)<=96*1024**2
    manifest=dict(revision='dotolink-seongsu-illustrated-region-v7-stations',bounds=grid['bounds'],
        mercatorBounds=grid['mercatorBounds'],groundSize=grid['groundSize'],atlasSize=[w,h],
        sourceSnapshotSha256=digest(snapshot),gridSha256=digest((ROOT/'source/grid.json').read_bytes()),
        exporterSha256=digest(Path(__file__).read_bytes()),panels=provenance,master=master,
        focus=dict(historicalArtworkSha256=digest(focus_raw),artworkSha256=digest(master_raw),
                   mercatorBounds=focus_geo['mercatorBounds'],crop=focus_crop,sampling='same-master'),
        entries=entries)
    files['manifest.json']=encode(manifest)
    imports=[];pairs=[]
    for i,e in enumerate(entries):
        imports.append(f"import page{i} from '../../../../assets/regional-vector/illustrated-region/{e['file']}';")
        pairs.append(f"  '{e['file']}': page{i},")
    modules='// Generated by generator/regional_art_pages.py; literal local assets only.\n'+ '\n'.join(imports)+'\nexport const ART_MODULES: Readonly<Record<string, number>> = {\n'+'\n'.join(pairs)+'\n};\n'
    return files,modules,atlas

if __name__=='__main__':
    files,modules,atlas=export()
    for name,raw in files.items():(ROOT/name).write_bytes(raw)
    (Path(__file__).resolve().parent.parent/'art-modules.ts').write_text(modules)
    print(f'Exported {len(files)-1} runtime pages; {sum(len(v) for k,v in files.items() if k!="manifest.json"):,} encoded bytes.')
