from types import SimpleNamespace
import json,sqlite3,tempfile,unittest
from pathlib import Path
from unittest.mock import patch
import osmium
from PIL import Image
from shapely.geometry import box,LineString
from city_guides import kind_for,width_for,create_tables,add_feature,draw_guide,checked_metadata,build_index,PROFILES,SOURCE_NAME,digest,bounds_intersect

class CityGuides(unittest.TestCase):
    def setUp(self):
        # Tiny synthetic fixtures must not depend on the developer disk reserve.
        # Dedicated budget tests override this; production limits remain unchanged.
        disk=patch('city_guides.shutil.disk_usage',return_value=SimpleNamespace(free=100*1024**3))
        disk.start();self.addCleanup(disk.stop)

    def test_sources_keep_building_water_green_and_rail_semantics(self):
        self.assertEqual(kind_for({'building':'train_station'},True),'building')
        self.assertEqual(kind_for({'railway':'rail'},False),'rail')
        self.assertIsNone(kind_for({'railway':'abandoned'},False))
        self.assertEqual(kind_for({'natural':'water'},True),'water')
        self.assertEqual(kind_for({'landuse':'forest'},True),'green')
        self.assertIsNone(kind_for({'landuse':'residential'},True))
        self.assertEqual(width_for({'highway':'residential','width':'6.5 m'},'road'),(6.5,'osm-width'))

    def test_aligned_neighbor_guide_pixels_share_geometry_and_edge_pavement(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);index=root/'features.sqlite'
            with sqlite3.connect(index) as db:
                create_tables(db)
                add_feature(db,'way/1','green',{'sourceId':'way/1','tags':{}},box(0,0,200,100))
                add_feature(db,'way/2','building',{'sourceId':'way/2','tags':{'building':'yes'}},box(70,25,130,65))
                add_feature(db,'way/3','road',{'sourceId':'way/3','tags':{'highway':'residential'},'widthMeters':8},LineString([(-2,0),(-2,100)]))
                add_feature(db,'way/4','building',{'sourceId':'way/4','tags':{'building':'yes'}},box(-30,65,30,90))
                db.execute('INSERT INTO metadata VALUES (?)',(json.dumps({'schemaVersion':1,'complete':True,'region':'seoul-city','sourceSha256':'a'*64,'maskSha256':'b'*64,'generatorSha256':'c'*64,'counts':{'green':1,'building':2,'road':1}}),))
            draw_guide(index,[0,0,100,100],512,root/'left.png')
            draw_guide(index,[50,0,150,100],512,root/'right.png')
            with Image.open(root/'left.png') as left,Image.open(root/'right.png') as right:
                self.assertEqual(left.crop((256,0,512,512)).tobytes(),right.crop((0,0,256,512)).tobytes())
                self.assertEqual(left.getpixel((1,300)),(245,229,200))
            draw_guide(index,[-50,0,50,100],512,root/'west.png')
            with Image.open(root/'left.png') as left,Image.open(root/'west.png') as west:
                self.assertEqual(left.crop((0,0,256,512)).tobytes(),west.crop((256,0,512,512)).tobytes())
            with self.assertRaisesRegex(ValueError,'input-changed'):checked_metadata(index,{'sourceSha256':'z'*64})

    def test_authoring_semantics_exclude_underground_and_off_canvas_tracks(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);index=root/'features.sqlite'
            with sqlite3.connect(index) as db:
                create_tables(db)
                for name,line,tunnel in [('visible',LineString([(0,50),(100,50)]),False),('underground',LineString([(0,30),(100,30)]),True),('outside',LineString([(150,0),(150,100)]),False)]:
                    add_feature(db,name,'rail',{'sourceId':name,'tags':{'railway':'rail',**({'tunnel':'yes'} if tunnel else {})},'widthMeters':3.2},line)
                add_feature(db,'station','building',{'sourceId':'station','tags':{'building':'train_station'}},box(20,60,40,80))
                db.execute('INSERT INTO metadata VALUES (?)',(json.dumps({'schemaVersion':1,'complete':True,'region':'seoul-city','sourceSha256':'a'*64,'maskSha256':'b'*64,'generatorSha256':'c'*64,'counts':{'rail':3,'building':1}}),))
            record=draw_guide(index,[0,0,100,100],512,root/'guide.png')
            self.assertEqual(record['visibleSemantics'],{'surfaceRailwayIds':['visible'],'stationBuildingIds':['station']})
            with Image.open(root/'guide.png') as image:self.assertEqual(image.getpixel((153,153)),(128,154,156))

    def test_transport_crossings_follow_source_layers_and_bridge_fallback(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);index=root/'features.sqlite'
            with sqlite3.connect(index) as db:
                create_tables(db)
                for name,y,tags in [('ground',20,{}),('footbridge',40,{'bridge':'yes'}),('explicit-ground',60,{'bridge':'yes','layer':'0'}),('upper',80,{'bridge':'yes','layer':'2'})]:
                    add_feature(db,name,'road',{'sourceId':name,'tags':{'highway':'pedestrian',**tags},'widthMeters':5},LineString([(0,y),(100,y)]))
                for name,x,tags in [('ground-rail',25,{}),('viaduct',75,{'bridge':'yes','layer':'1'})]:
                    add_feature(db,name,'rail',{'sourceId':name,'tags':{'railway':'rail',**tags},'widthMeters':3.2},LineString([(x,0),(x,100)]))
                db.execute('INSERT INTO metadata VALUES (?)',(json.dumps({'schemaVersion':1,'complete':True,'region':'seoul-city','sourceSha256':'a'*64,'maskSha256':'b'*64,'generatorSha256':'c'*64,'counts':{'road':4,'rail':2}}),))
            draw_guide(index,[0,0,100,100],500,root/'guide.png')
            with Image.open(root/'guide.png') as image:
                road=(245,229,200);rail=(147,139,120)
                self.assertEqual(image.getpixel((125,400)),rail)
                self.assertEqual(image.getpixel((125,300)),road)
                self.assertEqual(image.getpixel((125,200)),rail)
                self.assertEqual(image.getpixel((375,300)),rail)
                self.assertEqual(image.getpixel((375,100)),road)

    def test_ring_road_and_water_holes_preserve_underlying_land(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);index=root/'features.sqlite'
            with sqlite3.connect(index) as db:
                create_tables(db)
                add_feature(db,'green','green',{'sourceId':'green','tags':{}},box(0,0,100,100))
                add_feature(db,'water','water',{'sourceId':'water','tags':{}},box(45,30,80,70).difference(box(55,40,70,60)))
                add_feature(db,'ring','road',{'sourceId':'ring','tags':{'highway':'footway'},'widthMeters':3},LineString([(10,10),(90,10),(90,90),(10,90),(10,10)]))
                db.execute('INSERT INTO metadata VALUES (?)',(json.dumps({'schemaVersion':1,'complete':True,'region':'seoul-city','sourceSha256':'a'*64,'maskSha256':'b'*64,'generatorSha256':'c'*64,'counts':{'green':1,'water':1,'road':1}}),))
            draw_guide(index,[0,0,100,100],500,root/'guide.png')
            with Image.open(root/'guide.png') as image:
                self.assertEqual(image.getpixel((150,250)),(182,192,130))
                self.assertEqual(image.getpixel((250,250)),(148,186,180))
                self.assertEqual(image.getpixel((300,250)),(182,192,130))
                self.assertEqual(image.getpixel((50,250)),(245,229,200))

    def test_real_pbf_reader_indexes_fixed_area_and_way_then_resumes(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);pbf=root/SOURCE_NAME
            with osmium.SimpleWriter(str(pbf)) as writer:
                for ident,coord in enumerate([(127,37.5),(127.001,37.5),(127.001,37.501),(127,37.501)],1):
                    writer.add_node(osmium.osm.mutable.Node(id=ident,location=coord))
                for ident,coord in enumerate([(127,35),(127.001,35),(127.001,35.001),(127,35.001)],5):
                    writer.add_node(osmium.osm.mutable.Node(id=ident,location=coord))
                writer.add_way(osmium.osm.mutable.Way(id=10,nodes=[1,2,3,4,1],tags={'building':'yes'}))
                writer.add_way(osmium.osm.mutable.Way(id=11,nodes=[1,2],tags={'highway':'residential','width':'6'}))
                writer.add_way(osmium.osm.mutable.Way(id=12,nodes=[5,6,7,8,5],tags={'natural':'wood'}))
            mask=root/'mask.geojson';mask.write_text(json.dumps({'type':'Feature','properties':{},'geometry':{'type':'Polygon','coordinates':[[[126.99,37.49],[127.01,37.49],[127.01,37.51],[126.99,37.51],[126.99,37.49]]]}}))
            profile={'id':'seoul-city','maskSha256':digest(mask.read_bytes()),'bounds':[126.99,37.49,127.01,37.51]}
            real_factory=osmium.geom.GeoJSONFactory()
            class CheckedFactory:
                def create_linestring(self,item):return real_factory.create_linestring(item)
                def create_multipolygon(self,item):
                    if item.orig_id()==12:raise AssertionError('outside area must be filtered before factory')
                    return real_factory.create_multipolygon(item)
            with patch('city_guides.osmium.geom.GeoJSONFactory',return_value=CheckedFactory()),patch('city_guides.verified_archive',return_value={'fixture':True}),patch.dict(PROFILES,{'seoul-city':profile}):
                result=build_index(root,mask,'seoul-city',root/'index.sqlite')
                self.assertEqual(result['counts'],{'building':1,'road':1,'rail':0,'green':0,'water':0})
                self.assertEqual(build_index(root,mask,'seoul-city',root/'index.sqlite'),result)
                class InvalidFactory(CheckedFactory):
                    def create_multipolygon(self,item):
                        if item.orig_id()==10:raise RuntimeError('invalid area')
                        return super().create_multipolygon(item)
                with patch('city_guides.osmium.geom.GeoJSONFactory',return_value=InvalidFactory()):
                    with self.assertRaisesRegex(ValueError,'source-incomplete:1'):
                        build_index(root,mask,'seoul-city',root/'invalid.sqlite')
                self.assertFalse((root/'invalid.sqlite').exists())
                report=json.loads((root/'invalid.partial.issues.json').read_bytes())
                self.assertFalse(report['complete']);self.assertEqual(report['issues'][0]['sourceId'],'way/10')
                with self.assertRaisesRegex(ValueError,'incomplete'):checked_metadata(root/'invalid.partial.sqlite')


    def test_geographic_prefilter_preserves_enclosing_and_crossing_objects(self):
        self.assertTrue(bounds_intersect((0,0,20,20),(5,5,10,10)))
        self.assertTrue(bounds_intersect((0,7,20,7),(5,5,10,10)))
        self.assertFalse(bounds_intersect((0,0,2,2),(5,5,10,10)))

    def test_incomplete_index_cannot_be_used_for_art(self):
        with tempfile.TemporaryDirectory() as temp:
            p=Path(temp)/'incomplete.sqlite'
            with sqlite3.connect(p) as db:create_tables(db)
            with self.assertRaisesRegex(ValueError,'incomplete'):checked_metadata(p)

if __name__=='__main__':unittest.main()
