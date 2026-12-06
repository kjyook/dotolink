"""Assemble verified Seoul guide inputs without moving source coordinates."""
from pathlib import Path
import argparse,hashlib,json,re,shutil,sqlite3
import osmium
import pyarrow.parquet as pq
from shapely import from_wkb,to_wkb,make_valid
from shapely.geometry import shape,box,Polygon,Point
from shapely.ops import transform
from city_geometry import PROJECT
from city_guides import PROFILES,add_feature,checked_metadata,KEEP_TAGS
from city_sources import SOURCE_NAME,SOURCE_SHA256,verified_archive,sha_file
from city_batch import RESERVE
from painted_regions import encode,digest

CONTEXT=2000

def osm_source_ids(sources):
    result=[]
    for source in sources or []:
        # A height-only match does not identify the geometry's source.
        if source.get('dataset')!='OpenStreetMap' or source.get('property') not in ('','geometry','/geometry'):continue
        m=re.fullmatch(r'([wr])(\d+)@\d+',source.get('record_id') or '')
        if m:result.append(('way/' if m[1]=='w' else 'relation/')+m[2])
    return result

def exact_linework_polygon(coordinates):
    """Only a single area with every original boundary segment retained.

No buffer, snapping, simplification, moved vertex, or discarded polygon is
allowed. Ambiguous multi-area/collapsed results stay unresolved.
"""
    if len(coordinates)<4 or coordinates[0]!=coordinates[-1]:raise ValueError('source-open-ring')
    original=Polygon(coordinates);fixed=make_valid(original,method='linework')
    if fixed.geom_type!='Polygon' or not fixed.is_valid or fixed.is_empty:raise ValueError('source-ambiguous-linework')
    if original.area<=0 or not .99<=fixed.area/original.area<=1.01:raise ValueError('source-ambiguous-area-change')
    if fixed.bounds!=original.bounds or original.boundary.hausdorff_distance(fixed.boundary)>1e-12:
        raise ValueError('source-linework-changed')
    if any(fixed.boundary.distance(Point(p))>1e-12 for p in coordinates):raise ValueError('source-vertex-moved')
    return fixed

def issue_inputs(source_root,issues):
    pbf=Path(source_root)/SOURCE_NAME
    relation_ids={int(i['sourceId'].split('/')[1]) for i in issues if i['sourceId'].startswith('relation/')};relations={}
    for rel in osmium.FileProcessor(str(pbf)).with_filter(osmium.filter.EntityFilter(osmium.osm.RELATION)).with_filter(osmium.filter.IdFilter(relation_ids)):
        relations['relation/'+str(rel.id)]={'tags':{k:v for k,v in rel.tags if k in KEEP_TAGS},'members':[(m.type,m.ref,m.role) for m in rel.members]}
    way_ids={int(i['sourceId'].split('/')[1]) for i in issues if i['sourceId'].startswith('way/')}|{ref for r in relations.values() for kind,ref,role in r['members'] if kind=='w'};ways={}
    for way in osmium.FileProcessor(str(pbf)).with_locations().with_filter(osmium.filter.EntityFilter(osmium.osm.WAY)).with_filter(osmium.filter.IdFilter(way_ids)):
        if any(not node.location.valid() for node in way.nodes):raise ValueError('source-missing-issue-node')
        ways[way.id]={'tags':{k:v for k,v in way.tags if k in KEEP_TAGS},'coordinates':[(n.lon,n.lat) for n in way.nodes]}
    result={}
    for issue in issues:
        key=issue['sourceId'];number=int(key.split('/')[1])
        if key.startswith('way/'):
            if number not in ways:raise ValueError('source-missing-issue-way')
            result[key]=ways[number]
        else:
            rel=relations.get(key)
            if rel is None or any(kind!='w' or ref not in ways for kind,ref,role in rel['members']):raise ValueError('source-incomplete-issue-relation')
            result[key]={'tags':rel['tags'],'coordinates':[p for kind,ref,role in rel['members'] for p in ways[ref]['coordinates']]}
    return result

def read_supplement(source_root):
    root=Path(source_root)/'overture-2026-09-23.1';manifest_path=root/'seoul-selected/manifest.json'
    manifest=json.loads(manifest_path.read_bytes())
    if manifest['release']!='2026-09-23.1' or not manifest['selected'] or manifest['features']!=sum(v['features'] for v in manifest['selected']):raise ValueError('source-supplement-incomplete')
    count=0
    for entry in manifest['selected']:
        path=root/entry['file']
        if path.is_symlink() or not path.resolve().is_relative_to(root.resolve()) or sha_file(path)!=entry['sha256']:raise ValueError('source-supplement-changed')
        parquet=pq.ParquetFile(path)
        if parquet.metadata.num_rows!=entry['features']:raise ValueError('source-supplement-count')
        for batch in parquet.iter_batches(batch_size=2048):
            for row in batch.to_pylist():
                count+=1;yield row
    if count!=manifest['features']:raise ValueError('source-supplement-count')

def overlaps_existing(db,geometry):
    a,b,c,d=geometry.bounds
    rows=db.execute("SELECT f.geometry FROM features f JOIN extent e USING(id) WHERE f.kind='building' AND f.sourceId NOT LIKE 'overture/%' AND e.maxX>=? AND e.minX<=? AND e.maxY>=? AND e.minY<=?",(a,c,b,d))
    for (raw,) in rows:
        old=from_wkb(raw)
        if geometry.intersection(old).area>min(geometry.area,old.area)*.1:return True
    return False

def assemble(source_root,mask_path,partial,destination):
    verified_archive(source_root);mask_path=Path(mask_path);profile=PROFILES['seoul-city']
    if sha_file(mask_path)!=profile['maskSha256']:raise ValueError('source-mask-changed')
    territory=transform(PROJECT,shape(json.loads(mask_path.read_bytes())['geometry']));context=territory.buffer(CONTEXT)
    partial=Path(partial);destination=Path(destination)
    with sqlite3.connect(partial.as_uri()+'?mode=ro',uri=True) as rawdb:
        meta=json.loads(rawdb.execute('SELECT value FROM metadata').fetchone()[0])
        if meta['sourceSha256']!=SOURCE_SHA256 or meta['maskSha256']!=profile['maskSha256'] or meta.get('complete') is not False:raise ValueError('source-partial-identity')
        if rawdb.execute('PRAGMA quick_check').fetchone()[0]!='ok' or rawdb.execute('SELECT count(*) FROM features').fetchone()[0]!=sum(meta['counts'].values()):raise ValueError('source-partial-corrupt')
        if destination.exists() or destination.with_suffix('.assembling.sqlite').exists():raise ValueError('source-assembly-already-exists')
        if shutil.disk_usage(destination.parent).free<RESERVE+partial.stat().st_size*4:raise ValueError('source-storage-reserve')
        stage=destination.with_suffix('.assembling.sqlite');db=sqlite3.connect(stage);rawdb.backup(db)
    try:
        inputs=issue_inputs(source_root,meta['issues']);required={};resolutions=[]
        for issue in meta['issues']:
            key=issue['sourceId'];record=inputs[key];coords=record['coordinates']
            if not coords:raise ValueError('source-empty-issue-input')
            bounds=(min(p[0] for p in coords),min(p[1] for p in coords),max(p[0] for p in coords),max(p[1] for p in coords));extent=transform(PROJECT,box(*bounds))
            if not context.intersects(extent):resolutions.append({'sourceId':key,'method':'outside-validated-guide-context','bounds':bounds});continue
            required[key]={'issue':issue,'input':record,'extent':extent}
        candidates={key:[] for key in required}
        for row in read_supplement(source_root):
            for key in osm_source_ids(row['sources']):
                if key in candidates:candidates[key].append(row)
        for key,value in required.items():
            rows=candidates[key];record=value['input'];method=None
            if len(rows)==1:
                row=rows[0];geographic=from_wkb(row['geometry']);geometry=transform(PROJECT,geographic)
                if not geometry.is_valid or geometry.is_empty or geometry.distance(value['extent'])>5:raise ValueError('source-supplement-location-or-shape')
                provenance={'method':'same-osm-geometry-id-in-approved-overture-release','overtureId':row['id'],'sources':row['sources']}
            elif len(rows)>1:raise ValueError('source-ambiguous-supplement:'+key)
            elif key.startswith('way/'):
                geographic=exact_linework_polygon(record['coordinates']);geometry=transform(PROJECT,geographic)
                provenance={'method':'GEOS-linework-single-polygon-original-boundary-and-vertices-preserved','inputCoordinatesSha256':digest(encode(record['coordinates'])),'boundaryHausdorffDegrees':0,'vertexDisplacementDegrees':0}
            else:raise ValueError('source-unresolved-required-geometry:'+key)
            add_feature(db,key,value['issue']['kind'],{'sourceId':key,'kind':value['issue']['kind'],'tags':record['tags'],'resolution':provenance},geometry)
            resolutions.append({'sourceId':key,**provenance,'geometrySha256':digest(to_wkb(geometry))})
        db.commit();existing={key for (key,) in db.execute('SELECT sourceId FROM features WHERE kind="building"')};added=duplicate=outside=0;providers={}
        for row in read_supplement(source_root):
            if any(key in existing for key in osm_source_ids(row['sources'])):duplicate+=1;continue
            geographic=from_wkb(row['geometry']);geometry=transform(PROJECT,geographic)
            if not context.intersects(geometry.envelope):outside+=1;continue
            if geometry.geom_type not in ('Polygon','MultiPolygon') or not geometry.is_valid or geometry.is_empty:raise ValueError('source-invalid-supplement-building')
            if overlaps_existing(db,geometry):duplicate+=1;continue
            key='overture/'+row['id'];props={'sourceId':key,'kind':'building','tags':{'building':'yes'},'sources':row['sources'],'release':'2026-09-23.1'}
            add_feature(db,key,'building',props,geometry);added+=1
            for source in row['sources']:providers[source['dataset']]=providers.get(source['dataset'],0)+1
            if added%10000==0:db.commit();print(json.dumps({'addedBuildings':added}),flush=True)
        counts=dict(db.execute('SELECT kind,count(*) FROM features GROUP BY kind'))
        manifest=Path(source_root)/'overture-2026-09-23.1/seoul-selected/manifest.json'
        result={**meta,'complete':True,'issues':[],'counts':counts,'validatedContextMeters':CONTEXT,'municipalMask':json.loads(mask_path.read_bytes())['geometry'],
            'assembly':{'producerSha256':sha_file(__file__),'rawIndexSha256':sha_file(partial),'supplementManifestSha256':sha_file(manifest),'resolutions':resolutions,'addedBuildings':added,'duplicateBuildings':duplicate,'outsideContext':outside,'providers':providers}}
        db.execute('DELETE FROM metadata');db.execute('INSERT INTO metadata VALUES (?)',(json.dumps(result,ensure_ascii=False,sort_keys=True),));db.commit()
    finally:db.close()
    checked_metadata(stage);stage.rename(destination);destination.with_suffix('.json').write_bytes(encode(result));return result

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('source');p.add_argument('mask');p.add_argument('partial');p.add_argument('output');a=p.parse_args()
    result=assemble(a.source,a.mask,a.partial,a.output);print(json.dumps({'counts':result['counts'],'assembly':{k:v for k,v in result['assembly'].items() if k!='resolutions'}}))
