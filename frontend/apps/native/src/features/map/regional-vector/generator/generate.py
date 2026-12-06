"""Offline, deterministic ODbL detail generator. Requires Shapely 2.1.2.
Run from any directory; no network, randomness, provider data or runtime dependency.
"""
from pathlib import Path
import hashlib, json, math
from shapely.geometry import shape, mapping, Point, LineString, Polygon, box
from shapely.ops import transform, unary_union

ASSETS = Path(__file__).resolve().parents[5] / 'assets/regional-vector'
REVISION = 'dotolink-seongsu-vector-v1'
ORIGIN = (127.047, 37.545)
SX, SY = 111320 * math.cos(math.radians(ORIGIN[1])), 111320
BOUNDS = [127.0298, 37.53744728314696, 127.0642, 37.5526]
CANOPY_RADIUS = 4.8  # conservative circumscribed radius including transparent corners
CELL_METERS = 160

def metric(g):
    return transform(lambda x,y,z=None: ((x-ORIGIN[0])*SX,(y-ORIGIN[1])*SY), g)

def geographic(g):
    return transform(lambda x,y,z=None: (round(x/SX+ORIGIN[0],7),round(y/SY+ORIGIN[1],7)), g)

def pieces(g, kind):
    if g.is_empty: return []
    if g.geom_type == kind: return [g]
    return [p for q in getattr(g, 'geoms', []) for p in pieces(q,kind)]

def seed(s):
    return int(hashlib.sha256(s.encode()).hexdigest()[:8],16)

def encode(v):
    return (json.dumps(v,ensure_ascii=False,separators=(',',':'))+'\n').encode()

def roofs(g):
    if not g.is_valid or g.area < 45: return []
    return [p for p in pieces(g.buffer(-1.25, join_style='mitre'),'Polygon') if p.area>=20]

def ridge(g):
    r=list(g.exterior.coords)
    a,b=max(zip(r,r[1:]),key=lambda edge:math.dist(*edge))
    dx,dy=b[0]-a[0],b[1]-a[1];length=math.hypot(dx,dy)
    c=g.centroid;line=LineString([(c.x-dx,c.y-dy),(c.x+dx,c.y+dy)])
    return [p for p in pieces(line.intersection(g.buffer(-.65)),'LineString') if p.length>=6]

def generate(snapshot):
    inputs=[(f['properties'], metric(shape(f['geometry']))) for f in snapshot['features']]
    crop=metric(box(*BOUNDS))
    exclusions=[]
    for p,g in inputs:
        if p['kind'] in ['building','water']: exclusions.append(g.buffer(1.2))
        elif p['kind']=='road': exclusions.append(g.buffer(p['widthMeters']/2+1.5))
    excluded=unary_union(exclusions)
    features=[]
    def add(g,p):
        c=g.representative_point()
        p={**p,'cell':f'{math.floor(c.x/CELL_METERS)}:{math.floor(c.y/CELL_METERS)}'}
        coordinates=mapping(geographic(g))
        features.append({'type':'Feature','id':p['id'],'properties':p,'geometry':coordinates})
    for p,g in inputs:
        if p['kind']!='building': continue
        for i,r in enumerate(roofs(g.intersection(crop))):
            ident=f"{p['osmId']}/{i}";priority=seed(ident)
            props={'id':ident+'/roof','osmId':p['osmId'],'kind':'roof','priority':priority,'colour':'#BC795B' if priority%4==0 else '#D8C8AA'}
            add(r,props)
            for j,line in enumerate(ridge(r)):
                add(line,{**props,'id':ident+f'/ridge/{j}','kind':'ridge'})
    # One globally anchored grid; deduplicate overlapping green polygons.
    planted=set()
    for p,g in sorted(inputs,key=lambda x:x[0]['osmId']):
        if p['kind']!='green': continue
        safe=g.intersection(crop).difference(excluded).buffer(-CANOPY_RADIUS-.03)
        if safe.is_empty: continue
        x0,y0,x1,y1=safe.bounds
        for ix in range(math.floor(x0/16),math.ceil(x1/16)+1):
            for iy in range(math.floor(y0/16),math.ceil(y1/16)+1):
                key=f'{ix}:{iy}'
                if key in planted: continue
                value=seed(p['osmId']+'/tree/'+key)
                x=ix*16+((value%100)/100-.5)*5
                y=iy*16+(((value//100)%100)/100-.5)*5
                point=Point(x,y)
                if not safe.contains(point): continue
                planted.add(key);ident=p['osmId']+'/tree/'+key;priority=seed(ident)
                add(point,{'id':ident,'osmId':p['osmId'],'kind':'tree','priority':priority,'sparse':priority%3==0,'rotation':priority%360,'canopyRadiusMeters':CANOPY_RADIUS})
    features.sort(key=lambda f:(f['properties']['cell'],f['properties']['priority'],f['id']))
    return {'type':'FeatureCollection','features':features}

def count_coordinates(v):
    if isinstance(v,(list,tuple)) and v and isinstance(v[0],(int,float)):return 1
    return sum(count_coordinates(c) for c in v) if isinstance(v,(list,tuple)) else 0

def main():
    source=(ASSETS/'source/seongsu-input.json').read_bytes()
    provenance=json.loads((ASSETS/'source/provenance.json').read_text())
    assert hashlib.sha256(source).hexdigest()==provenance['snapshotSha256']
    data=generate(json.loads(source));raw=encode(data)
    coordinates=sum(count_coordinates(f['geometry']['coordinates'])for f in data['features'])
    assert len(raw)<=2*1024**2 and len(data['features'])<=8000 and coordinates<=100000
    (ASSETS/'seongsu-details.json').write_bytes(raw)
    metadata={'revision':REVISION,'bounds':BOUNDS,'origin':ORIGIN,'metersPerDegree':[SX,SY],'cellMeters':CELL_METERS,'snapshotSha256':provenance['snapshotSha256'],'generatorSha256':hashlib.sha256(Path(__file__).read_bytes()).hexdigest(),'generatorRuntime':'Python 3 + Shapely 2.1.2','runtimeSha256':hashlib.sha256(raw).hexdigest(),'encodedBytes':len(raw),'featureCount':len(data['features']),'coordinateCount':coordinates,'counts':{k:sum(f['properties']['kind']==k for f in data['features'])for k in ['roof','ridge','tree']},'license':'ODbL-1.0','attribution':'© OpenStreetMap contributors'}
    (ASSETS/'detail-manifest.json').write_text(json.dumps(metadata,ensure_ascii=False,indent=2)+'\n')
    print(json.dumps(metadata,indent=2))

if __name__=='__main__':main()
