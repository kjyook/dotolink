"""Extract municipal masks from pinned public relation geometry, not a bbox."""
from pathlib import Path
import argparse, importlib.metadata, json, math
import osmium
from shapely.geometry import shape, mapping, box
from shapely.ops import unary_union, transform
from shapely.prepared import prep
from pyproj import Transformer, Geod
from city_sources import SOURCE_NAME, verified_archive

MUNICIPALITIES = {
    'seoul-city': dict(iso='KR-11', name='서울특별시',
        roster='종로구 중구 용산구 성동구 광진구 동대문구 중랑구 성북구 강북구 도봉구 노원구 은평구 서대문구 마포구 양천구 강서구 구로구 금천구 영등포구 동작구 관악구 서초구 강남구 송파구 강동구'.split(),
        rosterReference='https://data.seoul.go.kr/link/districtList.do'),
    'daegu-city': dict(iso='KR-27', name='대구광역시',
        roster='중구 동구 서구 남구 북구 수성구 달서구 달성군 군위군'.split(),
        rosterReference='https://thegoodnight.daegu.go.kr/kr/community/community_04_6.asp'),
    'busan-city': dict(iso='KR-26', name='부산광역시',
        roster='중구 서구 동구 영도구 부산진구 동래구 남구 북구 해운대구 사하구 금정구 강서구 연제구 수영구 사상구 기장군'.split(),
        rosterReference='https://www.busan.go.kr/bhspintro02'),
}
PROJECT = Transformer.from_crs(4326, 3857, always_xy=True).transform
WORLD = math.pi * 6378137

def checked_polygon(value):
    polygon = shape(value)
    if polygon.geom_type not in ('Polygon','MultiPolygon') or polygon.is_empty or not polygon.is_valid:
        raise ValueError('municipal-invalid-geometry')
    a,b,c,d = polygon.bounds
    if not (-180 <= a < c <= 180 and -85.051129 < b < d < 85.051129):
        raise ValueError('municipal-invalid-bounds')
    return polygon

def expected_tiles(polygon, z):
    """Sparse world grid: positive intersection, retaining islands and holes."""
    polygon = transform(PROJECT, polygon)
    prepared = prep(polygon)
    a,b,c,d = polygon.bounds; step = 2*WORLD/2**z
    for y in range(math.floor((WORLD-d)/step), math.ceil((WORLD-b)/step)):
        for x in range(math.floor((a+WORLD)/step), math.ceil((c+WORLD)/step)):
            cell=box(-WORLD+x*step,WORLD-(y+1)*step,-WORLD+(x+1)*step,WORLD-y*step)
            if prepared.contains_properly(cell) or (prepared.intersects(cell) and polygon.intersection(cell).area > 0):
                yield z,x,y

def validate_municipality(parent, children, definition):
    if parent['tags'].get('ISO3166-2') != definition['iso'] or parent['tags'].get('admin_level') != '4':
        raise ValueError('municipal-identity')
    geometry = checked_polygon(parent['geometry'])
    selected = []
    for name in definition['roster']:
        candidates = [c for c in children if c['tags'].get('admin_level') == '6'
            and c['tags'].get('name:ko', c['tags'].get('name')) == name
            and geometry.covers(checked_polygon(c['geometry']).representative_point())]
        if len(candidates) != 1: raise ValueError('municipal-subdivision-ambiguous-or-missing:' + name)
        selected.append(candidates[0])
    union = unary_union([checked_polygon(c['geometry']) for c in selected])
    delta = transform(PROJECT, union.symmetric_difference(geometry)).area
    # Shared OSM edges should close exactly; tolerate only numerical projection roundoff.
    if delta > 1: raise ValueError('municipal-subdivision-union-mismatch:' + str(delta))
    return geometry, selected, delta

def extract(source_directory, destination):
    source=Path(source_directory); pbf=source/SOURCE_NAME
    provenance=verified_archive(source)
    reader=osmium.io.Reader(str(pbf),osmium.osm.NOTHING)
    try:
        header=reader.header()
        timestamp=header.get('osmosis_replication_timestamp')
        if timestamp != '2026-10-16T20:21:21Z':
            raise ValueError('municipal-source-snapshot')
        provenance={**provenance,'snapshotTimestamp':timestamp,
            'replicationSequence':header.get('osmosis_replication_sequence_number')}
    finally:
        reader.close()
    factory = osmium.geom.GeoJSONFactory()
    relations, areas = {}, {}
    processor = osmium.FileProcessor(str(pbf)).with_areas(osmium.filter.TagFilter(('boundary','administrative')))
    processor.with_filter(osmium.filter.EntityFilter(osmium.osm.RELATION | osmium.osm.AREA))
    processor.with_filter(osmium.filter.TagFilter(('boundary','administrative')))
    for item in processor:
        if item.tags.get('admin_level') not in ('4','6'): continue
        if item.is_relation():
            relations[item.id] = dict(id=item.id,version=item.version,timestamp=str(item.timestamp),
                tags={k:item.tags[k] for k in ['name','name:ko','admin_level','ISO3166-2'] if k in item.tags})
        elif item.is_area() and not item.from_way():
            areas[item.orig_id()] = json.loads(factory.create_multipolygon(item))
    combined = [dict(value,geometry=areas[key]) for key,value in relations.items() if key in areas]
    children = [r for r in combined if r['tags'].get('admin_level') == '6']
    root = Path(destination); root.mkdir(parents=True, exist_ok=True)
    summaries = []
    for region, definition in MUNICIPALITIES.items():
        parents = [r for r in combined if r['tags'].get('ISO3166-2') == definition['iso']]
        if len(parents)!=1: raise ValueError('municipal-parent-missing-or-ambiguous:' + region)
        parent = parents[0]
        geometry, selected, delta = validate_municipality(parent,children,definition)
        directory=root/region;directory.mkdir(exist_ok=True)
        mask={'type':'Feature','properties':{'region':region,'iso':definition['iso']},'geometry':mapping(geometry)}
        raw=(json.dumps(mask,ensure_ascii=False,separators=(',',':'))+'\n').encode()
        (directory/'mask.geojson').write_bytes(raw)
        from hashlib import sha256
        polygons=list(geometry.geoms) if geometry.geom_type=='MultiPolygon' else [geometry]
        area=abs(Geod(ellps='WGS84').geometry_area_perimeter(geometry)[0])/1_000_000
        record=dict(region=region,iso=definition['iso'],name=definition['name'],
            bounds=list(geometry.bounds),maskSha256=sha256(raw).hexdigest(),maskBytes=len(raw),
            source=provenance,parent={k:v for k,v in parent.items() if k!='geometry'},
            subdivisions=[{k:v for k,v in c.items() if k!='geometry'} for c in selected],
            rosterReference=definition['rosterReference'],unionDifferenceSquareMeters=delta,
            polygonCount=len(polygons),holeCount=sum(len(p.interiors) for p in polygons),areaSquareKm=area,
            runtime={k:importlib.metadata.version(k) for k in ['osmium','shapely','pyproj','Pillow']})
        (directory/'identity.json').write_text(json.dumps(record,ensure_ascii=False,indent=2)+'\n')
        summaries.append({k:record[k] for k in ['region','bounds','maskSha256','polygonCount','holeCount','areaSquareKm']})
    (root/'summary.json').write_text(json.dumps(summaries,ensure_ascii=False,indent=2)+'\n')
    return summaries

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('source_directory');parser.add_argument('destination')
    args=parser.parse_args();print(json.dumps(extract(args.source_directory,args.destination),ensure_ascii=False))
