"""Georeferenced painted city masters to sparse 512px XYZ; never generates art."""
from pathlib import Path
import argparse,hashlib,json,shutil,sqlite3
from PIL import Image,features,__version__ as pillow_version
from shapely.ops import transform
from city_batch import RESERVE
from city_boundary import protected_boundary_repairs
from city_codec import encode_city_v2,encoder_recipe
from city_geometry import expected_tiles,PROJECT
from city_inventory import PROFILES,mask_for,mask_pixels,write_inventory,verify_package,read_regular,strict_json,validate_recipe
from city_sources import SOURCE_SHA256,sha_file
from painted_regions import ASSETS,PaintedMaster,checked_file,mercator,lower_window,encode,digest
from raster_tiles import tile_bounds

EXPORT_BATCH_BYTES=128*512*512*4*3 # raw shard, delivery tile, archive/staging duplicate

def protected_inputs(root,manifest,profile):
    if profile['id']!='seoul-city':
        if manifest.get('protectedSeongsu'):raise ValueError('unexpected-protected-region')
        return []
    expected=json.loads((ASSETS/'illustrated-regions/seoul-city/protected-seongsu.json').read_bytes())
    selected=manifest.get('protectedSeongsu',{})
    if set(selected)!={'base','focus'}:raise ValueError('seoul-protected-source-missing')
    result=[]
    for role in ['base','focus']:
        entry=selected[role]
        if any(entry.get(k)!=expected[role][k] for k in ['sha256','size','mercatorBounds']):raise ValueError('seoul-protected-source-changed')
        if 'coreBounds' in entry:raise ValueError('seoul-protected-source-clipped')
        checked_file(root,entry)
        result.append(entry)
    return result

def load_city_master(root):
    root=Path(root);raw=read_regular(root,'master.json',16*1024**2);manifest=strict_json(raw)
    profile=PROFILES.get(manifest.get('region'))
    if profile is None or manifest.get('schemaVersion')!=2 or manifest.get('bounds')!=profile['bounds']:raise ValueError('city-master-identity')
    polygon=mask_for(root,profile);projected=transform(PROJECT,polygon)
    source=manifest.get('source',{})
    if source.get('sha256')!=SOURCE_SHA256:raise ValueError('city-master-source-snapshot')
    checked_file(root,source)
    for entry in manifest['panels']+manifest.get('repairs',[]):
        checked_file(root,entry['guide']);checked_file(root,entry['prompt'])
    protected=protected_inputs(root,manifest,profile)
    # Ordinary decoration cannot replace accepted originals. Explicit shared
    # edge paintings are confined to the adjoining guide halo; the focus stays
    # last and boundary validation rejects even intersecting its source area.
    boundary=protected_boundary_repairs(root,manifest,protected)
    repairs=manifest.get('repairs',[])+protected[:1]+boundary+protected[1:]
    master=PaintedMaster(root,list(projected.bounds),manifest['panels'],repairs,
        territory=projected,coverage_mask=lambda extent,size:mask_pixels(projected,extent,size))
    return profile,manifest,master,polygon,digest(raw)

def master_encoding(codec):
    if codec=='png':return {'format':'PNG','suffix':'.png','pillow':pillow_version,'library':features.version('zlib'),'options':{'compress_level':3}}
    if codec=='webp-lossless':return {'format':'WEBP','suffix':'.webp','pillow':pillow_version,'library':features.version('webp'),'options':{'lossless':True,'quality':100,'method':4,'exact':True}}
    raise ValueError('city-master-codec')

def export_city(root,destination,codec='webp',quality=90,master_codec='png'):
    root=Path(root);destination=Path(destination)
    if root.resolve()==destination.resolve() or destination.resolve().is_relative_to(root.resolve()):raise ValueError('city-public-output-inside-archive')
    raw_encoder=master_encoding(master_codec)
    profile,manifest,master,polygon,master_sha=load_city_master(root)
    destination.mkdir(parents=True,exist_ok=True)
    identity=dict(region=profile['id'],masterInputSha256=master_sha,maskSha256=profile['maskSha256'],encoder=encoder_recipe(codec,quality),masterEncoder=raw_encoder,
        exporterSha256=digest(Path(__file__).read_bytes()),samplerSha256=digest(Path(__file__).with_name('painted_regions.py').read_bytes()),
        encoderSha256=digest(Path(__file__).with_name('city_codec.py').read_bytes()),inventorySha256=digest(Path(__file__).with_name('city_inventory.py').read_bytes()))
    identity_path=destination/'export-input.json';identity_raw=encode(identity)
    if identity_path.exists() and read_regular(destination,'export-input.json',16384)!=identity_raw:raise ValueError('city-export-resume-input-changed')
    if shutil.disk_usage(destination).free<RESERVE+EXPORT_BATCH_BYTES:raise ValueError('city-export-storage-reserve')
    identity_path.write_bytes(identity_raw)
    shutil.copyfile(root/'municipal-mask.geojson',destination/'municipal-mask.geojson')
    if codec=='webp':shutil.copyfile(root/'encoding-proof.json',destination/'encoding-proof.json')
    preflight_recipe=dict(method='painted-image-composition-world-grid-v2',sourceSnapshotSha256=SOURCE_SHA256,maskSha256=profile['maskSha256'],masterInputSha256=master_sha,logicalMasterSha256='0'*64,encoders=[encoder_recipe(codec,quality)])
    if codec=='webp':preflight_recipe['encodingProofSha256']=sha_file(destination/'encoding-proof.json')
    validate_recipe(destination,preflight_recipe,profile)
    grid=root/'master-grid'/digest(identity_raw);grid.mkdir(parents=True,exist_ok=True)
    index=root/('export-'+digest(identity_raw)+'.sqlite')
    db=sqlite3.connect(index)
    db.execute('CREATE TABLE IF NOT EXISTS entries(key TEXT PRIMARY KEY, record TEXT, masterSha256 TEXT)')
    count=0
    try:
        projected=transform(PROJECT,polygon)
        for z in range(profile['maxzoom'],13,-1):
            for tile in expected_tiles(polygon,z):
                _,x,y=tile;key=f'base/tiles/{z}/{x}/{y}';raw_path=grid/str(z)/str(x)/f"{y}{raw_encoder['suffix']}";path=destination/key
                if count%128==0:
                    if min(shutil.disk_usage(root).free,shutil.disk_usage(destination).free)<RESERVE+EXPORT_BATCH_BYTES:raise ValueError('city-export-storage-reserve')
                    db.commit()
                count+=1
                old=db.execute('SELECT record,masterSha256 FROM entries WHERE key=?',(key,)).fetchone()
                if old:
                    entry=json.loads(old[0])
                    if not raw_path.is_file() or raw_path.is_symlink() or sha_file(raw_path)!=old[1]:
                        raise ValueError('city-export-checkpoint-corrupt')
                    if path.is_symlink() or path.exists():
                        if not path.is_file() or path.is_symlink() or sha_file(path)!=entry['sha256']:
                            raise ValueError('city-export-checkpoint-corrupt')
                    else:
                        # A verified lossless shard can rebuild a deleted tile or
                        # a new output directory without repainting the source.
                        with Image.open(raw_path) as restored:
                            raw,mime=encode_city_v2(restored.convert('RGBA'),codec,quality)
                        if digest(raw)!=entry['sha256'] or len(raw)!=entry['encodedBytes'] or mime!=entry['contentType']:
                            raise ValueError('city-export-recovery-mismatch')
                        path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(raw)
                    continue
                extent=tile_bounds(*tile)
                page=master.window(extent,(512,512)) if z==profile['maxzoom'] else lower_window(grid,z,x,y,raw_encoder['suffix'])
                page.putalpha(mask_pixels(projected,extent))
                raw_path.parent.mkdir(parents=True,exist_ok=True);page.save(raw_path,raw_encoder['format'],**raw_encoder['options'])
                raw,mime=encode_city_v2(page,codec,quality);path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(raw)
                entry=dict(key=key,tile=list(tile),width=512,height=512,encodedBytes=len(raw),sha256=digest(raw),contentType=mime)
                db.execute('INSERT INTO entries VALUES (?,?,?)',(key,json.dumps(entry),sha_file(raw_path)))
        db.commit();logical=hashlib.sha256()
        ledger_path=grid/'shards.jsonl'
        with ledger_path.open('wb') as out:
            for key,sha in db.execute('SELECT key,masterSha256 FROM entries ORDER BY key'):
                line=encode({'tile':list(map(int,key.split('/')[2:])),'sha256':sha});out.write(line);logical.update(line)
        recipe=dict(method='painted-image-composition-world-grid-v2',sourceSnapshotSha256=SOURCE_SHA256,maskSha256=profile['maskSha256'],
            masterInputSha256=master_sha,logicalMasterSha256=logical.hexdigest(),encoders=[encoder_recipe(codec,quality)],
            input=identity,sourceDetail='Export sampling does not create original detail.',
            protectedSeongsu=manifest.get('protectedSeongsu'))
        if codec=='webp':recipe['encodingProofSha256']=sha_file(destination/'encoding-proof.json')
        entries=(json.loads(record) for (record,) in db.execute('SELECT record FROM entries ORDER BY key'))
        write_inventory(destination,profile,recipe,entries)
        return verify_package(destination)
    finally:db.close()

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('master_directory');parser.add_argument('destination');parser.add_argument('--codec',choices=['jpeg','webp','png'],default='webp');parser.add_argument('--quality',type=int,default=90);parser.add_argument('--master-codec',choices=['png','webp-lossless'],default='png')
    args=parser.parse_args();print(json.dumps(export_city(args.master_directory,args.destination,args.codec,args.quality,args.master_codec)))
