"""Seoul Forest ornamental detail, pinned OSM only; no runtime generation.

Planting is illustrative, not a survey. No roof type is inferred from OSM IDs.
Run with Python 3 + Shapely 2.1.2, then test_forest.py.
"""
import hashlib, json, math
from pathlib import Path
from shapely.geometry import shape, mapping, Point, box
from shapely.ops import unary_union
from generate import ASSETS, metric, geographic, pieces, seed, encode, count_coordinates
from roofs import illustrated_roof

REVISION = 'dotolink-seoul-forest-v2'
BOUNDS = [127.0298, 37.53744728314696, 127.0472, 37.5526]

def noise(x, y):
    """Continuous world-anchored density, including deliberately open lawns."""
    ix, iy = math.floor(x / 75), math.floor(y / 75)
    u, v = x / 75 - ix, y / 75 - iy
    u, v = u*u*(3-2*u), v*v*(3-2*v)
    n = lambda a,b: (seed(f'forest:{a}:{b}') % 10000) / 10000
    return (n(ix,iy)*(1-u)+n(ix+1,iy)*u)*(1-v)+(n(ix,iy+1)*(1-u)+n(ix+1,iy+1)*u)*v

def generate(snapshot):
    inputs = [(f['properties'], metric(shape(f['geometry']))) for f in snapshot['features']]
    crop = metric(box(*BOUNDS))
    excluded = unary_union([g.buffer(p['widthMeters']/2+1.8) if p['kind']=='road' else g.buffer(1.6)
                           for p,g in inputs if p['kind'] in ('road','building','water')])
    features, plants = [], []
    def add(g, osm, kind, suffix, **props):
        # Short stable IDs and single OSM provenance field keep the combined
        # v1/v2 bundle below 2 MiB, without simplifying provider geometry.
        ident = f"{osm}/{kind}/{suffix}"
        rounded = geographic(g)
        if rounded.geom_type=='Polygon' and not rounded.is_valid:
            # Repair only numerical self-touching introduced by WGS84 rounding.
            # The original source and provider footprints are never rewritten.
            rounded=rounded.buffer(0)
        assert rounded.is_valid and not rounded.is_empty and rounded.geom_type==g.geom_type
        f = {'type':'Feature','id':ident,'properties':{'osmId':osm,'kind':kind,**props},
             'geometry':mapping(rounded)}
        (plants if kind=='plant' else features).append(f)
    used = set()
    # The first close-up is a fixed public scene, never the user's location.
    # Reserve its planting density before spending the remaining pack budget.
    closeup = metric(Point(127.0405, 37.54675))
    for p,g in sorted(inputs,key=lambda item:item[0]['osmId']):
        if p['kind'] not in ('green','water') or not g.is_valid: continue
        clipped = g.intersection(crop)
        if clipped.is_empty: continue
        if p['kind']=='water':
            # An inward shoreline and shallow band only. No invented shore.
            inner = clipped.buffer(-1.5)
            band = inner.difference(clipped.buffer(-7))
            for j,part in enumerate(pieces(band.simplify(.7,preserve_topology=True),'Polygon')):
                if part.area>40 and clipped.contains(part):
                    add(part,p['osmId'],'water',j)
            continue
        safe = clipped.difference(excluded).buffer(-.3)
        if safe.is_empty: continue
        x0,y0,x1,y1 = safe.bounds
        # Continuous ground material follows the semantic green polygon. Roads
        # are drawn above it in their original provider layers. Tonal groves and
        # plant crowns use the stricter exclusion geometry below.
        # Small seam-free pieces improve conservative provider coverage at tile
        # edges. All pieces have identical world-anchored material, no gutters.
        for ix in range(math.floor(x0/100),math.ceil(x1/100)):
            for iy in range(math.floor(y0/100),math.ceil(y1/100)):
                tile=box(ix*100,iy*100,(ix+1)*100,(iy+1)*100)
                for j,part in enumerate(pieces(clipped.buffer(-.25).intersection(tile).simplify(.1,preserve_topology=True),'Polygon')):
                    if part.area>200 and clipped.covers(part):
                        add(part,p['osmId'],'lawn',f'{ix}:{iy}:{j}')
        # Broad organic tonal patches: never expose a square world-index cell.
        for ix in range(math.floor(x0/70),math.ceil(x1/70)):
            for iy in range(math.floor(y0/70),math.ceil(y1/70)):
                n=seed(f'grove:{ix}:{iy}')
                if n%3: continue
                patch=Point(ix*70+n%35,iy*70+(n//35)%35).buffer(18+n%15,quad_segs=4)
                for j,part in enumerate(pieces(patch.intersection(safe).buffer(-.5).simplify(.3,preserve_topology=True),'Polygon')):
                    if part.area>200 and safe.covers(part):
                        add(part,p['osmId'],'green',f'{ix}:{iy}:{j}',tone=n%3)
        for ix in range(math.floor(x0/6),math.ceil(x1/6)+1):
            for iy in range(math.floor(y0/6),math.ceil(y1/6)+1):
                key=f'{ix}:{iy}'
                if key in used: continue
                n=seed(p['osmId']+key)
                x,y=ix*6+(n%100/100-.5)*4,iy*6+((n//100)%100/100-.5)*4
                density=noise(x,y)
                # Quiet open lawn interspersed with overlapping crowns.
                if (n%1000)/1000 > (.92 if density>.5 or safe.boundary.distance(Point(x,y))<20 else .45 if density>.32 else .14): continue
                shrub = n%9==0
                point=Point(x,y)
                if not safe.contains(point): continue
                radius = min((3.2 + n%3*.4) if shrub else (5+n%5*.6),safe.boundary.distance(point)-.12)
                if radius < (3 if shrub else 3.8): continue
                radius=math.floor(radius*10)/10
                if not safe.contains(point.buffer(radius+.08)): continue
                used.add(key)
                add(point,p['osmId'],'plant',key,variant=3 if shrub else 1+n%2,radius=round(radius,2),sparse=n%3!=0)
    # The illustrated roof profile follows the user's C-forest-story direction.
    # It is decorative cartography, independent of observed roof type tags.
    v1 = json.loads((ASSETS/'seongsu-details.json').read_text())
    roof_candidates=[f for f in v1['features'] if f['properties']['kind']=='roof']
    roof_candidates.sort(key=lambda f:(metric(shape(f['geometry'])).distance(closeup),f['id']))
    for f in roof_candidates[:60]:
        roof = metric(shape(f['geometry']))
        if not crop.contains(roof) or roof.distance(closeup)>155: continue
        for j,(kind,part,props) in enumerate(illustrated_roof(roof,f['properties']['osmId'])):
            add(part,f['properties']['osmId'],kind,f['id'].split('/')[-2]+f':{j}',**props)
    plants.sort(key=lambda f:(metric(shape(f['geometry'])).distance(closeup)>180,seed(f['id']),f['id']))
    # Use the remaining encoded budget, including the newline and v1 pack.
    remaining=2*1024**2-len((ASSETS/'seongsu-details.json').read_bytes())-len(encode({'type':'FeatureCollection','features':features}))
    for f in plants:
        size=len(encode(f))
        if size>remaining: break
        features.append(f);remaining-=size
    features.sort(key=lambda f:f['id'])
    return {'type':'FeatureCollection','features':features}

def main():
    raw_source=(ASSETS/'source/seongsu-input.json').read_bytes()
    provenance=json.loads((ASSETS/'source/provenance.json').read_text())
    assert hashlib.sha256(raw_source).hexdigest()==provenance['snapshotSha256']
    data=generate(json.loads(raw_source));raw=encode(data)
    v1=(ASSETS/'seongsu-details.json').read_bytes()
    count=sum(count_coordinates(f['geometry']['coordinates'])for f in data['features'])
    assert len(raw)+len(v1)<=2*1024**2,(len(raw),len(v1))
    assert len(data['features'])+len(json.loads(v1)['features'])<=8000
    assert count+14077<=100000
    (ASSETS/'seoul-forest-details-v2.json').write_bytes(raw)
    meta={'revision':REVISION,'bounds':BOUNDS,'snapshotSha256':provenance['snapshotSha256'],
          'generatorSha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),
          'roofGeneratorSha256':hashlib.sha256(Path(__file__).with_name('roofs.py').read_bytes()).hexdigest(),
          'runtimeSha256':hashlib.sha256(raw).hexdigest(),'encodedBytes':len(raw),
          'featureCount':len(data['features']),'coordinateCount':count,
          'counts':{k:sum(f['properties']['kind']==k for f in data['features'])for k in ('plant','green','lawn','water','roofplane','roofedge','roofgrain')},
          'license':'ODbL-1.0','attribution':'© OpenStreetMap contributors',
          'planting':'Illustrative deterministic vegetation, not surveyed individual trees',
          'roofs':'Decorative cartographic roof planes and seams, not observed roof types or materials'}
    (ASSETS/'seoul-forest-manifest-v2.json').write_text(json.dumps(meta,indent=2)+'\n')
    print(json.dumps(meta,indent=2))

if __name__=='__main__': main()
