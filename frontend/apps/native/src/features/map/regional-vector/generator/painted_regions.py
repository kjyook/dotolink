"""Offline city guide and sharded painted master → XYZ. No runtime map drawing.

Paintings/whole-object repairs are supplied by the author outside Git. Finest
world-grid PNG shards are the lossless logical master; all smaller zooms filter
that same master with neighbor pixels before clipping to a 512px XYZ extent.
"""
from pathlib import Path
import argparse, hashlib, json, math
from PIL import Image, ImageDraw, ImageChops, ImageFile, features, __version__ as pillow_version
from shapely.geometry import shape, box
from shapely.ops import unary_union, transform
from shapely.strtree import STRtree
from raster_tiles import WORLD, tile_bounds, coverage, encode_tile, bind_revision

R = 6378137.
ASSETS = Path(__file__).resolve().parents[5] / 'assets/regional-vector'
CATALOG = json.loads((ASSETS/'illustrated-regions/catalog.json').read_bytes())
BUSAN_LICENSE = json.loads((ASSETS/'illustrated-regions/busan-seomyeon-jeonpo/source-license.json').read_bytes())
DAEGU_LICENSE = json.loads((ASSETS/'illustrated-regions/daegu-central/source-license.json').read_bytes())
CITY_LICENSES = {v['region']:v['attribution'] for v in [BUSAN_LICENSE,DAEGU_LICENSE]}
PROFILES = {r['id']:{**r,'attribution':CITY_LICENSES[r['id']]} for r in CATALOG if r['id'] != 'seongsu' and not r.get('municipal')}
ORIGIN = 'https://dev.dotolink.example'
def digest(raw): return hashlib.sha256(raw).hexdigest()
def encode(value): return (json.dumps(value,indent=2,ensure_ascii=False)+'\n').encode()
def project(x,y,z=None): return R*math.radians(x), R*math.log(math.tan(math.pi/4+math.radians(y)/2))
def inverse(x,y): return math.degrees(x/R), math.degrees(2*math.atan(math.exp(y/R))-math.pi/2)
def mercator(bounds): return [*project(*bounds[:2]),*project(*bounds[2:])]
def rectangle(value):
    if not isinstance(value,list) or len(value)!=4 or not all(isinstance(n,(int,float)) and math.isfinite(n) for n in value) or value[0]>=value[2] or value[1]>=value[3]:
        raise ValueError('invalid-art-rectangle')
    return value

def checked_file(root, entry):
    name=entry.get('file','')
    path=(root/name).resolve()
    if not name or Path(name).is_absolute() or not path.is_relative_to(root.resolve()) or not path.is_file():
        raise ValueError('invalid-art-input-path')
    current=root
    for part in Path(name).parts:
        current=current/part
        if current.is_symlink(): raise ValueError('invalid-art-input-path')
    h=hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda:stream.read(1024*1024),b''): h.update(chunk)
    if h.hexdigest() != entry.get('sha256'): raise ValueError('art-input-digest-mismatch')
    return path

def pixel_mask(bounds,extent,size):
    a,b,c,d=extent; w,h=size; sa,sb,sc,sd=bounds
    rect=(max(0,min(w,math.ceil((sa-a)/(c-a)*w-.5))),max(0,min(h,math.ceil((d-sd)/(d-b)*h-.5))),
          max(0,min(w,math.ceil((sc-a)/(c-a)*w-.5))),max(0,min(h,math.ceil((d-sb)/(d-b)*h-.5))))
    mask=Image.new('L',size,0)
    if rect[2]>rect[0] and rect[3]>rect[1]: mask.paste(255,rect)
    return mask

def sample_window(source, crop, size):
    """Filter across the full source context before choosing output pixels."""
    crop=[float(round(v)) if abs(v-round(v))<1e-7 else v for v in crop]
    scale=max((crop[2]-crop[0])/size[0],(crop[3]-crop[1])/size[1])
    # Decode only the needed window to RGBA; the preserved large Seongsu JPEG
    # must not become an entire single RGBA canvas for every destination tile.
    halo=math.ceil(3*max(1,scale))+1
    window=(math.floor(crop[0])-halo,math.floor(crop[1])-halo,
            math.ceil(crop[2])+halo,math.ceil(crop[3])+halo)
    inner=(max(0,window[0]),max(0,window[1]),min(source.width,window[2]),min(source.height,window[3]))
    image=Image.new('RGBA',(window[2]-window[0],window[3]-window[1]))
    if inner[2]>inner[0] and inner[3]>inner[1]:
        image.paste(source.crop(inner).convert('RGBA'),(inner[0]-window[0],inner[1]-window[1]))
    crop=[crop[0]-window[0],crop[1]-window[1],crop[2]-window[0],crop[3]-window[1]]
    if scale<=1:
        return image.transform(size,Image.Transform.EXTENT,crop,Image.Resampling.BICUBIC)
    return image.resize(size,Image.Resampling.LANCZOS,box=crop)

def boundary_mask(blend,extent,size):
    """A deterministic world-coordinate feather, identical across XYZ windows."""
    required={'axis','line','negative','positive','span','endFade'}
    if set(blend) not in (required,required|{'edgeFade'}) or blend['axis'] not in ('x','y'):
        raise ValueError('invalid-boundary-blend')
    if not all(isinstance(v,(int,float)) and math.isfinite(v) for v in [blend['line'],blend['negative'],blend['positive'],blend['endFade'],*blend['span']]):raise ValueError('invalid-boundary-blend')
    if min(blend['negative'],blend['positive'],blend['endFade'])<=0 or len(blend['span'])!=2 or blend['span'][0]>=blend['span'][1]:raise ValueError('invalid-boundary-blend')
    edge=blend.get('edgeFade')
    if 'edgeFade' in blend and (type(edge) not in (int,float) or not math.isfinite(edge) or not 0<edge<=min(blend['negative'],blend['positive'])):
        raise ValueError('invalid-boundary-blend')
    a,b,c,d=extent;w,h=size
    def smooth(value):
        value=max(0,min(1,value));return round(255*value*value*(3-2*value))
    def crossing(value):
        delta=value-blend['line'];radius=blend['positive'] if delta>=0 else blend['negative']
        # A whole-object repair owns its interior. Only its outer strip blends;
        # mixing displaced old and corrected roads across the full repair would
        # leave a translucent duplicate road in the river or through a roof.
        return smooth((radius-abs(delta))/(edge if edge is not None else radius))
    def ending(value):return smooth(min(value-blend['span'][0],blend['span'][1]-value)/blend['endFade'])
    xfn,yfn=(crossing,ending) if blend['axis']=='x' else (ending,crossing)
    xs=bytes(xfn(a+(x+.5)*(c-a)/w) for x in range(w));ys=bytes(yfn(d-(y+.5)*(d-b)/h) for y in range(h))
    horizontal=Image.frombytes('L',(w,1),xs).resize(size,Image.Resampling.NEAREST)
    vertical=Image.frombytes('L',(1,h),ys).resize(size,Image.Resampling.NEAREST)
    return ImageChops.multiply(horizontal,vertical)

class PaintedMaster:
    """One logical painting, sampled in bounded world-coordinate windows."""
    def __init__(self, root, bounds, panels, repairs=(), territory=None, coverage_mask=None):
        self.root=Path(root); self.bounds=rectangle(bounds); self.panels=list(panels); self.repairs=list(repairs)
        envelope=box(*bounds)
        if territory is None: territory=envelope
        elif coverage_mask is None or not envelope.buffer(1e-7).covers(territory): raise ValueError('art-territory-mask')
        self.coverage_mask=coverage_mask
        cores=[]
        for entry in self.panels:
            extent=box(*rectangle(entry['mercatorBounds'])); core=box(*rectangle(entry['coreBounds']))
            if not extent.covers(core) or not envelope.covers(core): raise ValueError('art-core-outside')
            cores.append(core)
        merged=unary_union(cores)
        tolerance=max(1e-8,territory.area*1e-12)
        if territory.difference(merged).area>tolerance: raise ValueError('art-master-gap')
        if sum(c.intersection(territory).area for c in cores)-merged.intersection(territory).area>tolerance: raise ValueError('art-master-overlap')
        for entry in self.panels+self.repairs:
            rectangle(entry['mercatorBounds']); checked_file(self.root,entry)
            # Every source painting is opaque, with no panel-local empty region.
            with Image.open(self.root/entry['file']) as im:
                if 'A' in im.getbands() or 'transparency' in im.info:
                    alpha=im.getchannel('A') if 'A' in im.getbands() else im.convert('RGBA').getchannel('A')
                    if alpha.getextrema()!=(255,255): raise ValueError('art-input-alpha-hole')
                if list(im.size)!=entry['size']: raise ValueError('art-input-size-mismatch')
        self.entries=self.panels+self.repairs
        self.index=STRtree([box(*entry.get('coreBounds',entry['mercatorBounds'])) for entry in self.entries])
    def window(self,extent,size):
        extent=rectangle(list(extent)); canvas=Image.new('RGBA',size)
        ownership=Image.new('L',size)
        selection=box(*extent)
        # Tree lookup bounds work to intersecting paintings; sorted indices
        # preserve whole-object repair priority independently of query order.
        for index in sorted(self.index.query(selection)):
            entry=self.entries[index]
            clip=entry.get('coreBounds',entry['mercatorBounds'])
            if not selection.intersects(box(*clip)): continue
            a,b,c,d=entry['mercatorBounds']; ta,tb,tc,td=extent
            with Image.open(self.root/entry['file']) as source:
                crop=((ta-a)/(c-a)*source.width,(d-td)/(d-b)*source.height,
                      (tc-a)/(c-a)*source.width,(d-tb)/(d-b)*source.height)
                patch=sample_window(source,crop,size)
            # Global pixel centers choose the same owner in neighboring windows.
            owner=pixel_mask(clip,extent,size)
            if 'boundaryBlend' in entry:owner=ImageChops.multiply(owner,boundary_mask(entry['boundaryBlend'],extent,size))
            canvas.paste(patch,(0,0),owner)
            ownership.paste(255,(0,0,*size),owner)
        required=self.coverage_mask(extent,size) if self.coverage_mask else pixel_mask(self.bounds,extent,size)
        if ImageChops.subtract(required,ownership).getbbox(): raise ValueError('art-master-alpha-hole')
        canvas.putalpha(required)
        return canvas

def load_master(root):
    root=Path(root); raw=(root/'master.json').read_bytes(); manifest=json.loads(raw)
    region=PROFILES.get(manifest.get('region'))
    if not region or manifest.get('schemaVersion')!=1 or manifest.get('bounds')!=region['bounds']:
        raise ValueError('invalid-art-region')
    snapshot=checked_file(root,manifest['source'])
    source=json.loads(snapshot.read_bytes())
    if source.get('type')!='FeatureCollection' or not isinstance(source.get('features'),list): raise ValueError('invalid-art-guide-source')
    for entry in manifest['panels']+manifest.get('repairs',[]):
        for key in ['guide','prompt']:
            checked_file(root,entry[key])
    return region,manifest,PaintedMaster(root,mercator(region['bounds']),manifest['panels'],manifest.get('repairs',[])),digest(raw)

def guide(source_path, region_id, extent, width, destination):
    """Coordinate reference only; authoring uses imagegen to paint this layout."""
    region=PROFILES[region_id]; a,b,c,d=rectangle(extent); width=int(width)
    if width<=0: raise ValueError('invalid-guide-width')
    height=max(1,round(width*(d-b)/(c-a))); image=Image.new('RGB',(width,height),'#eadbc1'); draw=ImageDraw.Draw(image)
    scale=width/(c-a); territory=box(a,b,c,d); coordinates=lambda points:[((x-a)*scale,(d-y)*scale) for x,y in points]
    items=[(f['properties'],transform(project,shape(f['geometry']))) for f in json.loads(Path(source_path).read_bytes())['features']]
    def polygons(geometry,color,outline=None):
        if geometry.is_empty:return
        if geometry.geom_type=='Polygon':
            draw.polygon(coordinates(geometry.exterior.coords),fill=color)
            if outline:draw.line(coordinates(geometry.exterior.coords),fill=outline,width=max(1,round(scale*.45)),joint='curve')
            for ring in geometry.interiors:draw.polygon(coordinates(ring.coords),fill='#eadbc1')
        else:
            for child in getattr(geometry,'geoms',[]):polygons(child,color,outline)
    cos=math.cos(math.radians((region['bounds'][1]+region['bounds'][3])/2))
    for kind in ['green','water','road','rail','building']:
        for props,geometry in items:
            if props.get('kind')!=kind or not geometry.intersects(territory):continue
            if kind in ['road','rail']:geometry=geometry.buffer(props['widthMeters']/2/cos,join_style='round')
            color={'green':'#b6c082','water':'#94bab4','road':'#f5e5c8','rail':'#938b78','building':'#bb7857'}[kind]
            polygons(geometry.intersection(territory),color,'#5d4939' if kind=='building' else None)
    image.save(destination)
    return dict(region=region_id,mercatorBounds=extent,size=list(image.size),sha256=digest(Path(destination).read_bytes()))

def lower_window(directory,z,x,y,suffix=".png"):
    """Read neighbor lossless master shards, not already encoded JPEG tiles."""
    if suffix not in (".png", ".webp"):raise ValueError("invalid-master-shard-format")
    # Six source pixels of support for 2:1 Lanczos; include eight for rounding.
    image=Image.new('RGBA',(1040,1040)); left=x*1024-8; top=y*1024-8
    for row in range(top//512,(top+1039)//512+1):
        for col in range(left//512,(left+1039)//512+1):
            p=directory/str(z+1)/str(col)/f'{row}{suffix}'
            if p.exists():
                with Image.open(p) as shard:image.paste(shard,(col*512-left,row*512-top))
    return image.resize((512,512),Image.Resampling.LANCZOS,box=(8,8,1032,1032))

def encode_city_tile(page):
    # Pillow guesses a width*height optimized-JPEG buffer at q93. Detailed
    # city overviews can exceed that guess; reserve one bounded RGBA tile
    # without changing the protected encoder or its quality/subsampling.
    previous=ImageFile.MAXBLOCK
    try:
        ImageFile.MAXBLOCK=max(previous,512*512*4)
        return encode_tile(page)
    finally:
        ImageFile.MAXBLOCK=previous

def export(root,directory):
    region,manifest,master,master_input_sha=load_master(root)
    output=Path(directory); output.mkdir(parents=True,exist_ok=True)
    shards=Path(root)/'master-grid'; shards.mkdir(parents=True,exist_ok=True)
    bounds=master.bounds; maxzoom=region['maxzoom']; entries=[]; master_entries=[]
    for z in range(maxzoom,13,-1):
        for _,x,y in coverage(bounds,z):
            extent=tile_bounds(z,x,y)
            page=master.window(extent,(512,512)) if z==maxzoom else lower_window(shards,z,x,y)
            page.putalpha(pixel_mask(bounds,extent,(512,512)))
            raw_path=shards/str(z)/str(x)/f'{y}.png'; raw_path.parent.mkdir(parents=True,exist_ok=True)
            page.save(raw_path,'PNG',compress_level=3)
            master_entries.append(dict(tile=[z,x,y],sha256=digest(raw_path.read_bytes())))
            raw,mime=encode_city_tile(page); key=f'base/tiles/{z}/{x}/{y}'
            p=output/key;p.parent.mkdir(parents=True,exist_ok=True);p.write_bytes(raw)
            entries.append(dict(key=key,tile=[z,x,y],width=512,height=512,encodedBytes=len(raw),sha256=digest(raw),contentType=mime,coverage=extent))
    master_ledger=encode(master_entries); (Path(root)/'master-grid.json').write_bytes(master_ledger)
    profile={key:region[key] for key in ['id','bounds','maxzoom','attribution']}
    provenance=dict(method='painted-image-composition-world-grid',profile=profile,
        masterInputSha256=master_input_sha,logicalMasterSha256=digest(master_ledger),
        sourceSnapshotSha256=manifest['source']['sha256'],sourceProvenance=manifest['source'],
        sourceDetail='Resampling preserves the authored painting; it does not create new original detail.',
        exporterSha256=digest(Path(__file__).read_bytes()),
        tileEncoderSha256=digest(Path(__file__).with_name('raster_tiles.py').read_bytes()),
        jsonEncoderHelperSha256=digest(Path(__file__).with_name('regional_art_pages.py').read_bytes()),
        encoder=dict(pillow=pillow_version,jpeg=features.version('jpg'),zlib=features.version('zlib'),jpegTurbo=features.version('libjpeg_turbo')))
    provenance,revision=bind_revision(provenance,entries)
    tilejson=dict(tilejson='3.0.0',scheme='xyz',tileSize=512,bounds=region['bounds'],minzoom=14,maxzoom=maxzoom,
        tiles=[f"{ORIGIN}/maps/{region['id']}/{revision}/base/tiles/{{z}}/{{x}}/{{y}}"],attribution=region['attribution'])
    raw=encode(tilejson); key='base/tilejson.json';(output/key).write_bytes(raw)
    entries.append(dict(key=key,encodedBytes=len(raw),sha256=digest(raw),contentType='application/json'))
    release=dict(schemaVersion=1,region=region['id'],revision=revision,bounds=region['bounds'],base=dict(path=f"/maps/{region['id']}/{revision}/{key}",sha256=digest(raw)))
    (output/'release.json').write_bytes(encode(release))
    inventory=dict(schemaVersion=1,region=region['id'],revision=revision,bounds=region['bounds'],provenance=provenance,entries=entries,releaseSha256=digest(encode(release)))
    (output/'inventory.json').write_bytes(encode(inventory))
    return inventory

if __name__=='__main__':
    parser=argparse.ArgumentParser(); commands=parser.add_subparsers(dest='command',required=True)
    p=commands.add_parser('guide');p.add_argument('source');p.add_argument('region',choices=PROFILES);p.add_argument('destination');p.add_argument('--extent',type=float,nargs=4);p.add_argument('--width',type=int,default=3840)
    p=commands.add_parser('export');p.add_argument('source_directory');p.add_argument('destination')
    args=parser.parse_args()
    if args.command=='guide':result=guide(args.source,args.region,args.extent or mercator(PROFILES[args.region]['bounds']),args.width,args.destination)
    else:
        value=export(args.source_directory,args.destination)
        result=dict(region=value['region'],revision=value['revision'],objects=len(value['entries']),encodedBytes=sum(e['encodedBytes'] for e in value['entries']))
    print(json.dumps(result,ensure_ascii=False))
