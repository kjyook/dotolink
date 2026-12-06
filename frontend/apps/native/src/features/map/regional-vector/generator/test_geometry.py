"""Independent geometry/budget audit, no provider or network access."""
import unittest,json,hashlib,math
from pathlib import Path
from shapely.geometry import shape,Polygon,box,Point
from shapely.ops import unary_union
from generate import ASSETS,metric,roofs,ridge,generate,encode,CANOPY_RADIUS

class GeometryTests(unittest.TestCase):
 def test_courtyard_concavity_and_tiny(self):
  polygons=[Polygon([(0,0),(30,0),(30,30),(0,30)],holes=[[(10,10),(20,10),(20,20),(10,20)]]),Polygon([(0,0),(30,0),(30,8),(8,8),(8,30),(0,30)])]
  for g in polygons:
   for r in roofs(g):
    self.assertTrue(g.covers(r));self.assertGreater(r.boundary.distance(g.boundary),1.2)
    for line in ridge(r):self.assertTrue(r.covers(line))
  self.assertEqual(roofs(box(0,0,2,2)),[])
  self.assertEqual(roofs(Polygon([(0,0),(20,20),(0,20),(20,0),(0,0)])),[])
 def test_all_real_details_and_seed_reproduction(self):
  inputs=json.loads((ASSETS/'source/seongsu-input.json').read_text())
  actual=(ASSETS/'seongsu-details.json').read_bytes()
  generated=encode(generate(inputs))
  self.assertEqual(actual,generated)
  self.assertEqual(encode(generate(inputs)),generated)
  lookup={f['properties']['osmId']:(f['properties'],metric(shape(f['geometry'])))for f in inputs['features']}
  exclusions=[]
  for p,g in lookup.values():
   if p['kind']=='road':exclusions.append(g.buffer(p['widthMeters']/2+1.5))
   if p['kind'] in ['building','water']:exclusions.append(g.buffer(1.2))
  excluded=unary_union(exclusions)
  trees=set()
  for f in json.loads(actual)['features']:
   p=f['properties'];g=metric(shape(f['geometry']));source=lookup[p['osmId']][1]
   self.assertTrue(g.is_valid)
   if p['kind']=='tree':
    canopy=g.buffer(CANOPY_RADIUS)
    self.assertTrue(source.covers(canopy));self.assertFalse(canopy.intersects(excluded))
    coordinate=tuple(f['geometry']['coordinates']);self.assertNotIn(coordinate,trees);trees.add(coordinate)
   else:self.assertTrue(source.covers(g))
 def test_cross_boundary_roof_is_clipped_with_hole(self):
  g=Polygon([(-20,-20),(20,-20),(20,20),(-20,20)],holes=[[(-8,-8),(8,-8),(8,8),(-8,8)]])
  clipped=g.intersection(box(0,-30,30,30))
  for roof in roofs(clipped):self.assertTrue(clipped.covers(roof))

if __name__=='__main__':unittest.main()
