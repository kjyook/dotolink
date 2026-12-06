"""Bounded coordinate guides for painted municipalities, never runtime artwork.

The fixed PBF is indexed once in Mercator. Image generation supplies the painted
surface; these flat guides only constrain its geography and object semantics.
"""
from pathlib import Path
import argparse, fcntl, hashlib, json, math, os, re, shutil, sqlite3
import osmium
from PIL import Image, ImageDraw
from shapely import from_wkb, to_wkb
from shapely.geometry import shape, box
from shapely.ops import transform
from city_batch import RESERVE
from city_geometry import PROJECT
from city_inventory import PROFILES
from city_sources import SOURCE_NAME, SOURCE_SHA256, verified_archive, sha_file
from painted_regions import rectangle, inverse, digest, encode

VERSION = 1
ROAD_WIDTHS = {'motorway':24,'motorway_link':9,'trunk':20,'trunk_link':8,
    'primary':17,'primary_link':7,'secondary':14,'secondary_link':7,
    'tertiary':11,'tertiary_link':6,'residential':8,'unclassified':7,
    'service':5,'living_street':5,'pedestrian':5,'footway':2.5,
    'path':2.5,'cycleway':3,'steps':2,'track':3.5}
GREEN_LAND = {'forest','grass','meadow','recreation_ground','village_green','allotments','orchard','vineyard'}
GREEN_NATURAL = {'wood','scrub','grassland','heath','fell','wetland'}
KEEP_TAGS = ('building','natural','landuse','leisure','water','waterway','highway',
    'railway','public_transport','width','lanes','layer','bridge','tunnel')


def kind_for(tags, area):
    if area:
        if tags.get('building') and tags['building'] not in ('no','demolished','construction'):
            return 'building'
        if tags.get('natural')=='water' or tags.get('water') or tags.get('waterway')=='riverbank' or tags.get('landuse') in ('reservoir','basin'):
            return 'water'
        if tags.get('natural') in GREEN_NATURAL or tags.get('landuse') in GREEN_LAND or tags.get('leisure') in ('park','garden','nature_reserve','golf_course'):
            return 'green'
    else:
        if tags.get('highway') in ROAD_WIDTHS and tags.get('area')!='yes':return 'road'
        if tags.get('railway') in ('rail','light_rail','tram','subway','narrow_gauge') and tags.get('area')!='yes':return 'rail'
    return None


def width_for(tags, kind):
    width=tags.get('width','')
    if re.fullmatch(r'\d+(?:\.\d+)?(?:\s*m)?',width):
        number=float(width.rstrip('m').strip())
        if 0.5<=number<=100:return number,'osm-width'
    if kind=='rail':return 3.2,'cartographic-default'
    return ROAD_WIDTHS[tags['highway']],'cartographic-default'


def transport_order(item):
    kind,props,_=item;tags=props['tags']
    # Explicit source layer wins. A bridge without a layer is above ordinary
    # ground transport; the old road-then-rail passes hid pedestrian bridges.
    try:layer=int(tags['layer'])
    except (KeyError,TypeError,ValueError):layer=1 if tags.get('bridge') not in (None,'no') else 0
    return layer,0 if kind=='road' else 1,props['sourceId']


def create_tables(db):
    db.executescript('CREATE TABLE metadata(value TEXT NOT NULL);'
        'CREATE TABLE features(id INTEGER PRIMARY KEY, sourceId TEXT, kind TEXT NOT NULL, properties TEXT NOT NULL, geometry BLOB NOT NULL, UNIQUE(sourceId,kind));'
        'CREATE VIRTUAL TABLE extent USING rtree(id,minX,maxX,minY,maxY);')


def add_feature(db, source_id, kind, props, geometry):
    if geometry.is_empty:return
    if not geometry.is_valid:raise ValueError('guide-invalid-geometry:'+source_id)
    a,b,c,d=geometry.bounds
    row=db.execute('INSERT INTO features(sourceId,kind,properties,geometry) VALUES (?,?,?,?)',
        (source_id,kind,json.dumps(props,ensure_ascii=False,sort_keys=True),to_wkb(geometry))).lastrowid
    db.execute('INSERT INTO extent VALUES (?,?,?,?,?)',(row,a,c,b,d))


def checked_metadata(path, expected=None):
    path=Path(path)
    if path.is_symlink() or not path.is_file():raise ValueError('guide-index-path')
    with sqlite3.connect(path.as_uri()+'?mode=ro',uri=True) as db:
        if db.execute('PRAGMA quick_check').fetchone()[0]!='ok':raise ValueError('guide-index-corrupt')
        rows=db.execute('SELECT value FROM metadata').fetchall()
        if len(rows)!=1:raise ValueError('guide-index-incomplete')
        meta=json.loads(rows[0][0])
        if meta.get('complete') is not True or meta.get('schemaVersion')!=VERSION:raise ValueError('guide-index-incomplete')
        if expected and any(meta.get(k)!=v for k,v in expected.items()):raise ValueError('guide-index-input-changed')
        if db.execute('SELECT count(*) FROM features').fetchone()[0]!=sum(meta['counts'].values()):raise ValueError('guide-index-count')
        if db.execute('SELECT count(*) FROM extent').fetchone()[0]!=sum(meta['counts'].values()):raise ValueError('guide-index-count')
        return meta


def node_bounds(nodes):
    left=bottom=math.inf;right=top=-math.inf
    for node in nodes:
        if not node.location.valid():raise ValueError('guide-missing-node-location')
        x,y=node.lon,node.lat
        if not math.isfinite(x) or not math.isfinite(y):raise ValueError('guide-invalid-node-location')
        left=min(left,x);right=max(right,x);bottom=min(bottom,y);top=max(top,y)
    return None if left==math.inf else (left,bottom,right,top)


def bounds_intersect(first, second):
    return first is not None and first[0]<=second[2] and first[2]>=second[0] and first[1]<=second[3] and first[3]>=second[1]


def candidate_ways(pbf, geographic_bounds):
    # The source covers all Korea. Locate ways before area assembly so an
    # empty/malformed area elsewhere cannot block this municipality. Only IDs,
    # not every country's decoded geometry, are retained in memory.
    result=set()
    reader=osmium.FileProcessor(str(pbf)).with_locations().with_filter(osmium.filter.EntityFilter(osmium.osm.WAY))
    reader.with_filter(osmium.filter.KeyFilter(*KEEP_TAGS))
    for way in reader:
        tags=dict(way.tags)
        if kind_for(tags,False) is not None or kind_for(tags,True) is not None:
            if bounds_intersect(node_bounds(way.nodes),geographic_bounds):result.add(way.id)
    return result


def build_index(source_directory, mask_path, region, destination):
    source=verified_archive(source_directory);profile=PROFILES[region]
    mask_path=Path(mask_path)
    if mask_path.is_symlink() or sha_file(mask_path)!=profile['maskSha256']:raise ValueError('guide-mask-identity')
    municipal=transform(PROJECT,shape(json.loads(mask_path.read_bytes())['geometry']))
    # Context beyond the final municipal mask supports edge objects and halos.
    envelope=box(*municipal.bounds).buffer(4000)
    a,b,c,d=envelope.bounds;geographic_bounds=(*inverse(a,b),*inverse(c,d))
    expected=dict(schemaVersion=VERSION,region=region,sourceSha256=SOURCE_SHA256,
        maskSha256=profile['maskSha256'],generatorSha256=sha_file(__file__))
    destination=Path(destination).resolve();destination.parent.mkdir(parents=True,exist_ok=True)
    lock=os.open(str(destination)+'.lock',os.O_CREAT|os.O_RDWR|os.O_NOFOLLOW,0o600)
    with os.fdopen(lock,'a') as held:
        fcntl.flock(held,fcntl.LOCK_EX|fcntl.LOCK_NB)
        if destination.exists():return checked_metadata(destination,expected)
        if shutil.disk_usage(destination.parent).free<RESERVE+2*1024**3:raise ValueError('guide-storage-reserve')
        partial=destination.with_suffix('.partial.sqlite')
        # A partial left by an interrupted authoring run stays visible for recovery.
        fd=os.open(partial,os.O_CREAT|os.O_EXCL|os.O_WRONLY|os.O_NOFOLLOW,0o600);os.close(fd)
        db=sqlite3.connect(partial)
        try:
            create_tables(db);pbf=Path(source_directory)/SOURCE_NAME;nearby=candidate_ways(pbf,geographic_bounds)
            factory=osmium.geom.GeoJSONFactory();counts={k:0 for k in ('building','road','rail','green','water')};issues=[]
            processor=osmium.FileProcessor(str(Path(source_directory)/SOURCE_NAME)).with_areas(
                osmium.filter.KeyFilter('building','landuse','natural','leisure','water','waterway'))
            processor.with_filter(osmium.filter.EntityFilter(osmium.osm.WAY|osmium.osm.AREA))
            processor.with_filter(osmium.filter.KeyFilter('building','landuse','natural','leisure','water','waterway','highway','railway'))
            for item in processor:
                area=item.is_area();tags={k:item.tags[k] for k in (*KEEP_TAGS,'area') if k in item.tags};kind=kind_for(tags,area)
                if kind is None:continue
                source_id=('way/' if not area or item.from_way() else 'relation/')+str(item.orig_id() if area else item.id)
                if not area or item.from_way():
                    if (item.orig_id() if area else item.id) not in nearby:continue
                else:
                    # A relation may surround the viewport with all its nodes
                    # outside it. Test its complete bounds, not vertex inclusion.
                    bounds=node_bounds(node for ring in item.outer_rings() for node in ring)
                    if bounds is None:
                        issues.append({'sourceId':source_id,'kind':kind,'reason':'empty-relation'});continue
                    if not bounds_intersect(bounds,geographic_bounds):continue
                try:
                    raw=factory.create_multipolygon(item) if area else factory.create_linestring(item)
                except RuntimeError:
                    issues.append({'sourceId':source_id,'kind':kind,'reason':'invalid-source-area' if area else 'invalid-source-line'});continue
                geometry=transform(PROJECT,shape(json.loads(raw)))
                if not envelope.intersects(geometry.envelope):continue
                props={'sourceId':source_id,'kind':kind,'tags':tags}
                if kind in ('road','rail'):props['widthMeters'],props['widthBasis']=width_for(tags,kind)
                if geometry.is_empty or not geometry.is_valid:
                    issues.append({'sourceId':source_id,'kind':kind,'reason':'invalid-source-geometry'});continue
                add_feature(db,source_id,kind,props,geometry);counts[kind]+=1
                if sum(counts.values())%10000==0:db.commit()
            metadata={**expected,'complete':not issues,'issues':issues,'source':source,'counts':counts,'projection':'EPSG:3857',
                'contextMeters':4000,'bounds':profile['bounds'],'widthNote':'OSM width when valid; otherwise cartographic default. Centerlines are source geometry.'}
            db.execute('INSERT INTO metadata VALUES (?)',(json.dumps(metadata,ensure_ascii=False,sort_keys=True),));db.commit()
        finally:db.close()
        if issues:
            partial.with_suffix('.issues.json').write_bytes(encode(metadata))
            raise ValueError('guide-source-incomplete:'+str(len(issues)))
        checked_metadata(partial,expected);os.replace(partial,destination)
        return metadata


def read_features(path, extent):
    a,b,c,d=rectangle(list(extent));window=box(a,b,c,d)
    # A road centerline just outside the crop may still have visible pavement.
    a,b,c,d=window.buffer(100).bounds
    with sqlite3.connect(Path(path).resolve().as_uri()+'?mode=ro',uri=True) as db:
        rows=db.execute('SELECT f.kind,f.properties,f.geometry FROM extent e JOIN features f USING(id) '
            'WHERE e.maxX>=? AND e.minX<=? AND e.maxY>=? AND e.minY<=? ORDER BY f.sourceId',(a,c,b,d))
        for kind,props,raw in rows:
            geometry=from_wkb(raw)
            if geometry.intersects(window) or kind in ('road','rail') and geometry.distance(window)<=100:
                yield kind,json.loads(props),geometry


def draw_guide(index, extent, width, destination):
    meta=checked_metadata(index);a,b,c,d=rectangle(list(extent))
    if type(width)!=int or not 256<=width<=8192:raise ValueError('guide-size')
    height=round(width*(d-b)/(c-a))
    if not 256<=height<=8192:raise ValueError('guide-size')
    image=Image.new('RGB',(width,height),'#eadbc1');draw=ImageDraw.Draw(image);scale=width/(c-a)
    crop=box(a,b,c,d)
    if 'validatedContextMeters' in meta:
        context=transform(PROJECT,shape(meta['municipalMask'])).buffer(meta['validatedContextMeters'])
        if not context.covers(crop):raise ValueError('guide-outside-validated-context')
    coordinates=lambda points:[((x-a)*scale,(d-y)*scale) for x,y in points]
    items=list(read_features(index,extent));counts={k:sum(row[0]==k for row in items) for k in ('building','road','rail','green','water')}
    def polygon(geometry,color,outline=None):
        if geometry.is_empty:return
        if geometry.geom_type=='Polygon':
            if geometry.interiors:
                # A ring road or water island must reveal the already drawn
                # land beneath its hole, not erase it to the beige background.
                mask=Image.new('L',image.size);painter=ImageDraw.Draw(mask)
                painter.polygon(coordinates(geometry.exterior.coords),fill=255)
                for ring in geometry.interiors:painter.polygon(coordinates(ring.coords),fill=0)
                image.paste(color,(0,0),mask)
            else:draw.polygon(coordinates(geometry.exterior.coords),fill=color)
            if outline:draw.line(coordinates(geometry.exterior.coords),fill=outline,width=max(1,round(scale*.45)),joint='curve')
        else:
            for child in getattr(geometry,'geoms',[]):polygon(child,color,outline)
    lat=inverse((a+c)/2,(b+d)/2)[1];cos=math.cos(math.radians(lat))
    ordered=[row for target in ('green','water') for row in items if row[0]==target]
    ordered+=sorted((row for row in items if row[0] in ('road','rail')),key=transport_order)
    ordered.extend(row for row in items if row[0]=='building')
    for kind,props,geometry in ordered:
        if kind in ('road','rail'):
            if props['tags'].get('tunnel')=='yes':continue
            geometry=geometry.buffer(props['widthMeters']/2/cos,join_style='round')
        color={'green':'#b6c082','water':'#94bab4','road':'#f5e5c8','rail':'#938b78','building':'#bb7857'}[kind]
        if kind=='building':
            station=props['tags'].get('building')=='train_station' or props['tags'].get('railway')=='station' or props['tags'].get('public_transport')=='station'
            color='#809a9c' if station else ['#bb7857','#bb9679','#c99169','#ccbca1'][int(hashlib.sha256(props['sourceId'].encode()).hexdigest()[:8],16)%4]
        # Let the raster canvas clip real edges. Outlining an intersected
        # polygon would invent a wall along a panel boundary.
        polygon(geometry,color,'#5d4939' if kind=='building' else None)
    # Retrieval includes nearby centerlines for pavement context. Only actual
    # visible surface features may be described to the painting model.
    surface_rails=[props['sourceId'] for kind,props,geometry in items if kind=='rail' and props['tags'].get('tunnel')!='yes' and geometry.buffer(props['widthMeters']/2/cos).intersects(crop)]
    stations=[props['sourceId'] for kind,props,geometry in items if kind=='building' and geometry.intersects(crop) and (props['tags'].get('building')=='train_station' or props['tags'].get('railway')=='station' or props['tags'].get('public_transport')=='station')]
    destination=Path(destination);destination.parent.mkdir(parents=True,exist_ok=True);image.save(destination)
    record={'region':meta['region'],'sourceSha256':meta['sourceSha256'],'maskSha256':meta['maskSha256'],
        'indexGeneratorSha256':meta['generatorSha256'],'indexSha256':sha_file(index),'guideRendererSha256':sha_file(__file__),
        'assembly':meta.get('assembly'),'mercatorBounds':list(extent),'size':[width,height],
        'counts':counts,'visibleSemantics':{'surfaceRailwayIds':surface_rails,'stationBuildingIds':stations},'sha256':sha_file(destination),'use':'Coordinate guide only; not painted artwork.'}
    destination.with_suffix('.json').write_bytes(encode(record));return record

if __name__=='__main__':
    parser=argparse.ArgumentParser();sub=parser.add_subparsers(dest='command',required=True)
    index=sub.add_parser('index');index.add_argument('source');index.add_argument('mask');index.add_argument('region',choices=PROFILES);index.add_argument('output')
    guide=sub.add_parser('guide');guide.add_argument('index');guide.add_argument('output');guide.add_argument('--bounds',type=float,nargs=4,required=True);guide.add_argument('--width',type=int,default=2048)
    args=parser.parse_args()
    if args.command=='index':result=build_index(args.source,args.mask,args.region,args.output)
    else:result=draw_guide(args.index,args.bounds,args.width,args.output)
    print(json.dumps(result,ensure_ascii=False))
