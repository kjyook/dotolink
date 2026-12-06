import unittest,sqlite3
from shapely.geometry import box
from city_assemble import osm_source_ids,exact_linework_polygon,overlaps_existing
from city_guides import create_tables,add_feature

class CityAssembly(unittest.TestCase):
    def test_only_geometry_source_ids_can_resolve_a_footprint(self):
        values=[{'dataset':'OpenStreetMap','property':'','record_id':'w123@5'}, {'dataset':'OpenStreetMap','property':'height','record_id':'w987@2'}, {'dataset':'OpenStreetMap','property':'/geometry','record_id':'r456@1'}, {'dataset':'Other','property':'','record_id':'w999@1'}]
        self.assertEqual(osm_source_ids(values),['way/123','relation/456'])

    def test_linework_cannot_move_vertices_close_missing_edges_or_drop_parts(self):
        ring=[(0,0),(5,0),(5,5),(0,5),(0,0)]
        self.assertEqual(list(exact_linework_polygon(ring).exterior.coords),ring)
        for wrong in [ring[:-1],[(0,0),(4,4),(0,4),(4,0),(0,0)],[(0,0),(1,0),(2,0),(0,0)]]:
            with self.assertRaises(ValueError):exact_linework_polygon(wrong)

    def test_supplement_dedup_keeps_adjacent_and_canonical_same_dataset_parts(self):
        with sqlite3.connect(':memory:') as db:
            create_tables(db);add_feature(db,'way/1','building',{},box(0,0,10,10))
            add_feature(db,'overture/two','building',{},box(20,0,30,10))
            self.assertTrue(overlaps_existing(db,box(1,1,9,9)))
            self.assertFalse(overlaps_existing(db,box(10,0,20,10)))
            self.assertFalse(overlaps_existing(db,box(21,1,29,9)))

if __name__=='__main__':unittest.main()
