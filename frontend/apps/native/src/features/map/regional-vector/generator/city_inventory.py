"""Bounded offline city-v2 inventory. No network or publication side effects."""
from pathlib import Path, PurePosixPath
import hashlib,json,math,sqlite3,tempfile
import numpy as np
from PIL import Image
from shapely import intersects_xy
from shapely.geometry import box
from shapely.ops import transform
from shapely.prepared import prep
from city_codec import validate_tile,MAX_BYTES
from city_geometry import checked_polygon,expected_tiles,PROJECT
from city_sources import SOURCE_SHA256
from painted_regions import CATALOG,ASSETS,encode,digest
from raster_tiles import tile_bounds

ROOT_LIMIT=16*1024**2
SHARD_LIMIT=4*1024**2
SHARD_ENTRIES=4096
SEOUL_LICENSE=json.loads((ASSETS/'illustrated-regions/seoul-city/source-license.json').read_bytes())
PROFILES={r['id']:{**r,'attribution':SEOUL_LICENSE['attribution'] if r['id']=='seoul-city' else '© OpenStreetMap contributors · ODbL'} for r in CATALOG if r.get('municipal')}
ORIGIN='https://dev.dotolink.example'

def read_regular(root,name,limit):
    if not isinstance(name,str) or not name:raise ValueError('city-invalid-path')
    relative=PurePosixPath(name)
    if not isinstance(name,str) or relative.is_absolute() or str(relative)!=name or any(p in ('','..','.') for p in relative.parts) or '\\' in name:
        raise ValueError('city-invalid-path')
    path=Path(root)
    if path.is_symlink():raise ValueError('city-symlink')
    for part in relative.parts:
        path=path/part
        if path.is_symlink():raise ValueError('city-symlink')
    if not path.is_file() or not 0<path.stat().st_size<=limit:raise ValueError('city-file-size')
    raw=path.read_bytes()
    if not 0<len(raw)<=limit:raise ValueError('city-file-size')
    return raw

def strict_json(raw):
    def pairs(items):
        result={}
        for key,value in items:
            if key in result:raise ValueError('city-duplicate-json-key')
            result[key]=value
        return result
    return json.loads(raw,object_pairs_hook=pairs,parse_constant=lambda _: (_ for _ in ()).throw(ValueError('city-nonfinite-json')))

def mask_for(root,profile):
    raw=read_regular(root,'municipal-mask.geojson',ROOT_LIMIT)
    if digest(raw)!=profile['maskSha256']:raise ValueError('city-mask-digest')
    value=strict_json(raw)
    if value.get('type')!='Feature' or value.get('properties',{}).get('region')!=profile['id']:raise ValueError('city-mask-region')
    polygon=checked_polygon(value['geometry'])
    if list(polygon.bounds)!=profile['bounds']:raise ValueError('city-mask-envelope')
    return polygon

def mask_pixels(polygon,extent,size=(512,512)):
    cell=box(*extent);prepared=prep(polygon)
    if prepared.covers(cell):return Image.new('L',size,255)
    if not prepared.intersects(cell):return Image.new('L',size,0)
    a,b,c,d=extent
    xs=a+(np.arange(size[0])+.5)*(c-a)/size[0]
    ys=d-(np.arange(size[1])+.5)*(d-b)/size[1]
    values=intersects_xy(polygon,xs[None,:],ys[:,None])
    return Image.fromarray(values.astype('uint8')*255)

def entry_shape(entry,profile):
    import re
    key=entry.get('key','');meta=key=='base/tilejson.json'
    match=re.fullmatch(r'base/tiles/(0|[1-9][0-9]*)/(0|[1-9][0-9]*)/(0|[1-9][0-9]*)',key)
    base={'key','encodedBytes','sha256','contentType'}
    if set(entry)!=(base if meta else base|{'tile','width','height'}) or not (meta or match):raise ValueError('city-entry-shape')
    if not re.fullmatch(r'[a-f0-9]{64}',entry['sha256']) or type(entry['encodedBytes'])!=int or not 0<entry['encodedBytes']<=(16384 if meta else MAX_BYTES):raise ValueError('city-entry-identity')
    if meta:
        if entry['contentType']!='application/json':raise ValueError('city-metadata-type')
    else:
        z,x,y=map(int,match.groups())
        if not 14<=z<=profile['maxzoom'] or not (0<=x<2**z and 0<=y<2**z) or entry['tile']!=[z,x,y] or entry['width']!=512 or entry['height']!=512 or entry['contentType'] not in ('image/jpeg','image/png','image/webp'):raise ValueError('city-tile-entry')
    return meta

def validate_recipe(root,recipe,profile):
    import re
    if (recipe.get('method')!='painted-image-composition-world-grid-v2'
        or recipe.get('sourceSnapshotSha256')!=SOURCE_SHA256
        or recipe.get('maskSha256')!=profile['maskSha256']
        or not re.fullmatch(r'[a-f0-9]{64}',recipe.get('masterInputSha256',''))
        or not re.fullmatch(r'[a-f0-9]{64}',recipe.get('logicalMasterSha256',''))):
        raise ValueError('city-recipe-source-chain')
    encoders=recipe.get('encoders')
    if not isinstance(encoders,list) or not 1<=len(encoders)<=3:raise ValueError('city-recipe-encoders')
    codecs=set()
    for e in encoders:
        if e.get('codec') not in ('jpeg','webp','png') or e['codec'] in codecs or e.get('storedSize')!=[512,512] or e.get('boundary')!='lossless-png':raise ValueError('city-recipe-encoder')
        codecs.add(e['codec'])
        if e['codec']!='png' and (type(e.get('quality'))!=int or not 90<=e['quality']<=96):raise ValueError('city-recipe-quality')
        if not all(isinstance(e.get(k),str) and e[k] for k in ['pillow','library']):raise ValueError('city-recipe-library')
        if e['codec']=='jpeg' and e.get('subsampling')!=0:raise ValueError('city-recipe-subsampling')
    if 'webp' in codecs:
        raw=read_regular(root,'encoding-proof.json',16384)
        if digest(raw)!=recipe.get('encodingProofSha256'):raise ValueError('city-encoding-proof-digest')
        proof=strict_json(raw)
        ios=proof.get('runtime',{});android=proof.get('android',{})
        if (proof.get('storedSize')!=[512,512] or ios.get('sdk')!='MapLibre 6.26.0-pinpop.1'
            or not ios.get('observedZooms') or ios.get('androidObserved') is not True or ios.get('result')!='displayed'
            or android.get('sdk')!='MapLibre Native android-sdk-opengl 13.2.0'
            or not android.get('observedZooms') or android.get('result')!='displayed'):
            raise ValueError('city-encoding-platform-proof')
    return {'image/'+('jpeg' if c=='jpeg' else c) for c in codecs}|{'image/png'}

def binding(profile,recipe_sha,tiles_sha):
    return dict(region=profile['id'],bounds=profile['bounds'],sourceSha256=SOURCE_SHA256,
        maskSha256=profile['maskSha256'],recipeSha256=recipe_sha,encodedTilesSha256=tiles_sha)

def write_inventory(root,profile,recipe,entries):
    """External tiles already exist; spill sort state, never retain a city canvas."""
    root=Path(root);root.mkdir(parents=True,exist_ok=True)
    mask_for(root,profile)
    validate_recipe(root,recipe,profile)
    recipe_raw=encode(recipe);(root/'recipe.json').write_bytes(recipe_raw)
    with tempfile.TemporaryDirectory(prefix='pinpop-city-index-') as temporary:
        db=sqlite3.connect(str(Path(temporary)/'entries.sqlite'))
        try:
            db.execute('CREATE TABLE entries (key TEXT PRIMARY KEY, record TEXT NOT NULL)')
            for entry in entries:
                if entry_shape(entry,profile):raise ValueError('city-metadata-is-generated')
                try:db.execute('INSERT INTO entries VALUES (?,?)',(entry['key'],json.dumps(entry,sort_keys=True,separators=(',',':'))))
                except sqlite3.IntegrityError as error:raise ValueError('city-duplicate-entry') from error
            db.commit();tiles=hashlib.sha256()
            for (record,) in db.execute('SELECT record FROM entries ORDER BY key'):tiles.update(encode(json.loads(record)))
            bound=binding(profile,digest(recipe_raw),tiles.hexdigest());revision=digest(encode(bound))
            tilejson=dict(tilejson='3.0.0',scheme='xyz',tileSize=512,bounds=profile['bounds'],minzoom=14,maxzoom=profile['maxzoom'],
                tiles=[f"{ORIGIN}/maps/{profile['id']}/{revision}/base/tiles/{{z}}/{{x}}/{{y}}"],attribution=profile['attribution'])
            raw=encode(tilejson);(root/'base').mkdir(exist_ok=True);(root/'base/tilejson.json').write_bytes(raw)
            entry=dict(key='base/tilejson.json',encodedBytes=len(raw),sha256=digest(raw),contentType='application/json')
            db.execute('INSERT INTO entries VALUES (?,?)',(entry['key'],json.dumps(entry)));db.commit()
            release=dict(schemaVersion=1,region=profile['id'],bounds=profile['bounds'],revision=revision,
                base=dict(path=f"/maps/{profile['id']}/{revision}/base/tilejson.json",sha256=digest(raw)))
            release_raw=encode(release);(root/'release.json').write_bytes(release_raw)
            shards=[];pending=[];count=encoded=0
            directory=root/'inventory';directory.mkdir(exist_ok=True)
            def flush():
                if not pending:return
                raw=encode(pending)
                if len(raw)>SHARD_LIMIT:raise ValueError('city-shard-size')
                name=f'inventory/{len(shards):06d}.json'
                (root/name).write_bytes(raw)
                shards.append(dict(path=name,sha256=digest(raw),bytes=len(raw),entryCount=len(pending)))
                pending.clear()
            for (record,) in db.execute('SELECT record FROM entries ORDER BY key'):
                entry=json.loads(record);pending.append(entry);count+=1;encoded+=entry['encodedBytes']
                if len(pending)==SHARD_ENTRIES:flush()
            flush()
            inventory=dict(schemaVersion=2,**bound,revision=revision,releaseSha256=digest(release_raw),entryCount=count,encodedBytes=encoded,shards=shards)
            raw=encode(inventory)
            if len(raw)>ROOT_LIMIT or len(shards)>4096:raise ValueError('city-root-size')
            (root/'inventory.json').write_bytes(raw)
            return inventory
        finally:db.close()

def verify_package(root,profiles=PROFILES):
    root=Path(root)
    inventory=strict_json(read_regular(root,'inventory.json',ROOT_LIMIT))
    if inventory.get('schemaVersion')!=2 or inventory.get('region') not in profiles:raise ValueError('city-root-identity')
    profile=profiles[inventory['region']]
    polygon=mask_for(root,profile);projected=transform(PROJECT,polygon)
    recipe_raw=read_regular(root,'recipe.json',ROOT_LIMIT)
    allowed_mimes=validate_recipe(root,strict_json(recipe_raw),profile)
    bound=binding(profile,digest(recipe_raw),inventory.get('encodedTilesSha256'))
    required={'schemaVersion',*bound,'revision','releaseSha256','entryCount','encodedBytes','shards'}
    if set(inventory)!=required or any(inventory[k]!=v for k,v in bound.items()) or inventory['revision']!=digest(encode(bound)):raise ValueError('city-revision-binding')
    if not isinstance(inventory['shards'],list) or not 1<=len(inventory['shards'])<=4096:raise ValueError('city-shards')
    release_raw=read_regular(root,'release.json',16384);release=strict_json(release_raw)
    if digest(release_raw)!=inventory['releaseSha256']:raise ValueError('city-release-digest')
    revision=inventory['revision'];count=encoded=0;last='';tiles=hashlib.sha256();tilejson_sha=None
    with tempfile.TemporaryDirectory(prefix='pinpop-city-coverage-') as temporary:
        db=sqlite3.connect(str(Path(temporary)/'coverage.sqlite'))
        try:
            db.executescript('CREATE TABLE expected(key TEXT PRIMARY KEY); CREATE TABLE actual(key TEXT PRIMARY KEY);')
            db.execute('INSERT INTO expected VALUES (?)',('base/tilejson.json',))
            for z in range(14,profile['maxzoom']+1):
                db.executemany('INSERT INTO expected VALUES (?)',((f'base/tiles/{z}/{x}/{y}',) for _,x,y in expected_tiles(polygon,z)))
            db.commit()
            for index,shard in enumerate(inventory['shards']):
                if set(shard)!={'path','sha256','bytes','entryCount'} or shard['path']!=f'inventory/{index:06d}.json':raise ValueError('city-shard-order')
                raw=read_regular(root,shard['path'],SHARD_LIMIT)
                if len(raw)!=shard['bytes'] or digest(raw)!=shard['sha256']:raise ValueError('city-shard-digest')
                entries=strict_json(raw)
                if not isinstance(entries,list) or not 1<=len(entries)<=SHARD_ENTRIES or len(entries)!=shard['entryCount']:raise ValueError('city-shard-count')
                for entry in entries:
                    meta=entry_shape(entry,profile);key=entry['key']
                    if key<=last:raise ValueError('city-entry-order-or-duplicate')
                    last=key
                    if db.execute('SELECT 1 FROM expected WHERE key=?',(key,)).fetchone() is None:raise ValueError('city-outside-coverage')
                    db.execute('INSERT INTO actual VALUES (?)',(key,))
                    raw=read_regular(root,key,16384 if meta else MAX_BYTES)
                    if len(raw)!=entry['encodedBytes'] or digest(raw)!=entry['sha256']:raise ValueError('city-object-digest')
                    if meta:
                        value=strict_json(raw);tilejson_sha=digest(raw)
                        expected=dict(tilejson='3.0.0',scheme='xyz',tileSize=512,bounds=profile['bounds'],minzoom=14,maxzoom=profile['maxzoom'],
                            tiles=[f"{ORIGIN}/maps/{profile['id']}/{revision}/base/tiles/{{z}}/{{x}}/{{y}}"],attribution=profile['attribution'])
                        if value!=expected:raise ValueError('city-tilejson')
                    else:
                        if entry['contentType'] not in allowed_mimes:raise ValueError('city-unselected-encoder')
                        image=validate_tile(raw,entry['contentType'])
                        alpha=mask_pixels(projected,tile_bounds(*entry['tile']))
                        if image.getchannel('A').tobytes()!=alpha.tobytes():raise ValueError('city-alpha-coverage')
                        tiles.update(encode(entry))
                    count+=1;encoded+=len(raw)
            db.commit()
            if db.execute('SELECT key FROM expected EXCEPT SELECT key FROM actual LIMIT 1').fetchone():raise ValueError('city-missing-coverage')
        finally:db.close()
    expected_release=dict(schemaVersion=1,region=profile['id'],bounds=profile['bounds'],revision=revision,
        base=dict(path=f"/maps/{profile['id']}/{revision}/base/tilejson.json",sha256=tilejson_sha))
    if release!=expected_release or tiles.hexdigest()!=inventory['encodedTilesSha256'] or count!=inventory['entryCount'] or encoded!=inventory['encodedBytes']:raise ValueError('city-final-identity')
    return dict(region=profile['id'],revision=revision,entryCount=count,encodedBytes=encoded,inventorySha256=digest(read_regular(root,'inventory.json',ROOT_LIMIT)))

if __name__=='__main__':
    import argparse
    parser=argparse.ArgumentParser();parser.add_argument('directory');args=parser.parse_args()
    print(json.dumps(verify_package(args.directory)))
