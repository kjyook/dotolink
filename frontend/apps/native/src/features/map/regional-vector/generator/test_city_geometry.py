import unittest
from shapely.geometry import box, mapping, Polygon, MultiPolygon
from shapely.ops import transform
from pyproj import Transformer
from city_geometry import checked_polygon, expected_tiles, validate_municipality, WORLD


def relation(identifier, geometry, name, level='6', iso=None):
    tags={'name:ko':name,'admin_level':level}
    if iso:tags['ISO3166-2']=iso
    return {'id':identifier,'tags':tags,'geometry':mapping(geometry)}


class MunicipalityTests(unittest.TestCase):
    def setUp(self):
        self.definition={'iso':'KR-11','roster':['서쪽','동쪽']}
        self.parent=relation(1,box(126,36,128,38),'서울특별시','4','KR-11')
        self.children=[relation(2,box(126,36,127,38),'서쪽'),relation(3,box(127,36,128,38),'동쪽')]

    def test_identity_and_complete_roster_union(self):
        geometry,children,delta=validate_municipality(self.parent,self.children,self.definition)
        self.assertEqual([c['id'] for c in children],[2,3])
        self.assertEqual(delta,0)
        self.assertEqual(geometry.area,4)

    def test_name_alone_is_not_municipal_identity(self):
        for tags in [{'name:ko':'서울특별시','admin_level':'4'},
                     {'ISO3166-2':'KR-11','admin_level':'6'}]:
            with self.assertRaisesRegex(ValueError,'municipal-identity'):
                validate_municipality({**self.parent,'tags':tags},self.children,self.definition)

    def test_missing_duplicate_or_wrong_level_child_is_closed(self):
        wrong={**self.children[0],'tags':{**self.children[0]['tags'],'admin_level':'7'}}
        for children in [self.children[:1],self.children+[self.children[0]],[wrong,self.children[1]]]:
            with self.assertRaisesRegex(ValueError,'ambiguous-or-missing'):
                validate_municipality(self.parent,children,self.definition)

    def test_child_gap_or_extra_territory_is_rejected(self):
        for east in [box(127.1,36,128,38),box(127,36,128.1,38)]:
            with self.assertRaisesRegex(ValueError,'union-mismatch'):
                validate_municipality(self.parent,[self.children[0],relation(3,east,'동쪽')],self.definition)

    def test_invalid_nonarea_and_out_of_world_geometry_are_rejected(self):
        for geometry in [{'type':'Point','coordinates':[127,37]},
                         mapping(Polygon([(126,36),(128,38),(126,38),(128,36),(126,36)])),
                         mapping(box(126,85,128,86))]:
            with self.assertRaises(ValueError):checked_polygon(geometry)

    def test_sparse_xyz_preserves_island_and_omits_hole_and_bbox_gap(self):
        z=6;step=2*WORLD/2**z
        def cell_window(x0,y0,x1,y1):
            return box(-WORLD+x0*step,WORLD-y1*step,-WORLD+x1*step,WORLD-y0*step)
        outer=cell_window(32.25,29.25,35.75,32.75)
        hole=cell_window(32.9,29.9,34.1,31.1)
        land=Polygon(outer.exterior.coords,[hole.exterior.coords])
        island=cell_window(38.25,30.25,38.75,30.75)
        inverse=Transformer.from_crs(3857,4326,always_xy=True).transform
        geographic=transform(inverse,MultiPolygon([land,island]))
        wanted={(z,x,y) for y in range(29,33) for x in range(32,36)}-{(z,33,30)}
        wanted.add((z,38,30))
        actual=list(expected_tiles(geographic,z))
        self.assertEqual(set(actual),wanted)
        self.assertEqual(len(actual),len(wanted))
        self.assertEqual(actual,sorted(actual,key=lambda tile:(tile[2],tile[1])))

if __name__=='__main__':unittest.main()
