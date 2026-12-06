"""Offline CDN XYZ export from the accepted georeferenced painted master.

No runtime assets or benchmark runner. All zooms sample the same globally aligned
master; a tile is exactly 512px with no ImageSource gutter in its extent.
"""
from pathlib import Path
import argparse, hashlib, io, json, math
from PIL import Image, features, __version__ as pillow_version
from regional_art_pages import ROOT, ASSETS, R, digest, encode, ll
Image.MAX_IMAGE_PIXELS = 250_000_000
WORLD = math.pi * R
ORIGIN = 'https://dev.dotolink.example'
ATTRIBUTION = '© OpenStreetMap contributors · ODbL'

def tile_bounds(z, x, y):
    step = 2 * WORLD / 2**z
    return [-WORLD+x*step, WORLD-(y+1)*step, -WORLD+(x+1)*step, WORLD-y*step]

def coverage(bounds, z):
    a,b,c,d = bounds; step = 2*WORLD / 2**z
    return [(z,x,y) for y in range(math.floor((WORLD-d)/step), math.ceil((WORLD-b)/step))
            for x in range(math.floor((a+WORLD)/step), math.ceil((c+WORLD)/step))]

def sample(image, bounds, selection, z, x, y):
    a,b,c,d = bounds; ta,tb,tc,td = tile_bounds(z,x,y)
    # Preserve the fractional world-pixel extent; filter before tile clipping.
    crop = [(ta-a)/(c-a)*image.width, (d-td)/(d-b)*image.height,
            (tc-a)/(c-a)*image.width, (d-tb)/(d-b)*image.height]
    # Round only floating-point roundoff at exact source pixel boundaries.
    crop = [float(round(v)) if abs(v-round(v)) < 1e-7 else v for v in crop]
    scale = max((crop[2]-crop[0])/512, (crop[3]-crop[1])/512)
    if scale > 1:
        # EXTENT's fixed 4x4 bicubic interpolation aliases when shrinking.
        # resize widens its reconstruction filter with the reduction factor.
        source = image
        if crop[0] < 0 or crop[1] < 0 or crop[2] > image.width or crop[3] > image.height:
            # Supply transparent context at the outer master edge. RGBA resize
            # filters premultiplied alpha, avoiding a dark fringe in valid pixels.
            halo = math.ceil(3*scale)+1
            window = (math.floor(crop[0])-halo, math.floor(crop[1])-halo,
                      math.ceil(crop[2])+halo, math.ceil(crop[3])+halo)
            source = image.crop(window)
            crop = [crop[0]-window[0], crop[1]-window[1],
                    crop[2]-window[0], crop[3]-window[1]]
        page = source.resize((512,512), Image.Resampling.LANCZOS, box=crop)
    else:
        # Keep already detailed/overzoomed artwork unchanged.
        page = image.transform((512,512), Image.Transform.EXTENT, crop, Image.Resampling.BICUBIC)
    sa,sb,sc,sd = selection; step=(tc-ta)/512
    # Explicit center-sample coverage: no invented pixels outside the region/focus.
    x0=max(0,min(512,math.ceil((sa-ta)/step-.5))); x1=max(0,min(512,math.ceil((sc-ta)/step-.5)))
    y0=max(0,min(512,math.ceil((td-sd)/step-.5))); y1=max(0,min(512,math.ceil((td-sb)/step-.5)))
    alpha=Image.new('L',(512,512),0)
    if x1>x0 and y1>y0: alpha.paste(255,(x0,y0,x1,y1))
    page.putalpha(alpha)
    return page

def encode_tile(page):
    out=io.BytesIO()
    if page.getchannel('A').getextrema()==(255,255):
        page.convert('RGB').save(out,'JPEG',quality=93,subsampling=0,optimize=True)
        mime='image/jpeg'
    else:
        page.save(out,'PNG',optimize=True);mime='image/png'
    return out.getvalue(),mime

def bind_revision(provenance, entries):
    bound=dict(provenance, encodedTilesSha256=digest(encode(entries)))
    return bound,digest(encode(bound))

def inputs():
    grid=json.loads((ROOT/'source/grid.json').read_bytes())
    master=json.loads((ROOT/'source/master.json').read_bytes())
    raw=(ROOT/'source/master-artwork.jpg').read_bytes()
    snapshot=(ASSETS/'source/seongsu-input.json').read_bytes()
    assert digest(raw)==master['artworkSha256']
    assert digest(snapshot)==grid['sourceSnapshotSha256']==master['sourceSnapshotSha256']
    assert master['mercatorBounds']==grid['mercatorBounds']
    for field,filename in [('generatorSha256','regional_art_master.py'),('stitcherSha256','regional_art_stitch.py')]:
        assert master[field]==digest(Path(__file__).with_name(filename).read_bytes())
    for repair in [*master['paintingRepairs'],*master['paintedRetouches']]:
        for source in [*repair['files'].values(),repair['prompt']]:
            assert source['sha256']==digest((ASSETS/source['file']).read_bytes())
    focus=json.loads((ASSETS/'illustrated-200m/source/georeference.json').read_bytes())
    image=Image.open(io.BytesIO(raw)).convert('RGBA'); assert list(image.size)==master['size']
    provenance=dict(master=master, gridSha256=digest((ROOT/'source/grid.json').read_bytes()),
                    sourceSnapshotSha256=digest(snapshot),sourceProvenance=json.loads((ASSETS/'source/provenance.json').read_bytes()),sourceProvenanceSha256=digest((ASSETS/'source/provenance.json').read_bytes()),
                    exporterSha256=digest(Path(__file__).read_bytes()),encoder=dict(pillow=pillow_version,jpeg=features.version('jpg'),zlib=features.version('zlib'),jpegTurbo=features.version('libjpeg_turbo')),focusBounds=focus['mercatorBounds'],
                    originalFocusSha256=digest((ASSETS/'illustrated-200m/source/artwork.png').read_bytes()))
    return image,grid,focus,provenance

def export(directory):
    image,grid,focus,provenance=inputs()
    root=Path(directory); root.mkdir(parents=True,exist_ok=True)
    entries=[]
    parts=[('base',range(14,19),grid['mercatorBounds']),('focus',range(17,20),focus['mercatorBounds'])]
    for role,zooms,bounds in parts:
        geo=[*ll(bounds[0],bounds[1]),*ll(bounds[2],bounds[3])]
        for z in zooms:
            for _,x,y in coverage(bounds,z):
                raw,mime=encode_tile(sample(image,grid['mercatorBounds'],bounds,z,x,y))
                key=f'{role}/tiles/{z}/{x}/{y}'; p=root/key; p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(raw)
                entries.append(dict(key=key,tile=[z,x,y],width=512,height=512,encodedBytes=len(raw),sha256=digest(raw),contentType=mime,coverage=tile_bounds(z,x,y)))
    # Content-address every actual encoded image, not only its source/encoder.
    provenance,revision=bind_revision(provenance,entries)
    release=dict(schemaVersion=1,region='seongsu',bounds=grid['bounds'],revision=revision)
    for role,zooms,bounds in parts:
        geo=[*ll(bounds[0],bounds[1]),*ll(bounds[2],bounds[3])]
        tj=dict(tilejson='3.0.0',scheme='xyz',tileSize=512,bounds=geo,minzoom=min(zooms),maxzoom=max(zooms),
                tiles=[f'{ORIGIN}/maps/seongsu/{revision}/{role}/tiles/{{z}}/{{x}}/{{y}}'],attribution=ATTRIBUTION)
        key=f'{role}/tilejson.json';raw=encode(tj);(root/key).write_bytes(raw)
        entries.append(dict(key=key,encodedBytes=len(raw),sha256=digest(raw),contentType='application/json'))
        release[role]=dict(path=f'/maps/seongsu/{revision}/{key}',sha256=digest(raw))
    (root/'release.json').write_bytes(encode(release))
    inventory=dict(schemaVersion=1,region='seongsu',revision=revision,bounds=grid['bounds'],provenance=provenance,entries=entries,
                   releaseSha256=digest(encode(release)))
    (root/'inventory.json').write_bytes(encode(inventory))
    return inventory

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('directory'); args=parser.parse_args()
    m=export(args.directory)
    print(json.dumps(dict(region=m['region'],revision=m['revision'],objects=len(m['entries']),encodedBytes=sum(e['encodedBytes'] for e in m['entries']))))
