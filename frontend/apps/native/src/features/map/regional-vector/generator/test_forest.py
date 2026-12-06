"""Offline containment / reproducibility audit for the illustrated profile."""
import hashlib,json,unittest
from shapely.geometry import shape,box,Polygon,mapping
from shapely.ops import unary_union
from generate import ASSETS,metric,encode
from forest import BOUNDS,generate,noise
from roofs import illustrated_roof

class ForestAudit(unittest.TestCase):
 def test_snapshot_and_deterministic_bundle(self):
  source=(ASSETS/'source/seongsu-input.json').read_bytes()
  manifest=json.loads((ASSETS/'seoul-forest-manifest-v2.json').read_text())
  raw=(ASSETS/'seoul-forest-details-v2.json').read_bytes()
  self.assertEqual(hashlib.sha256(source).hexdigest(),manifest['snapshotSha256'])
  self.assertEqual(hashlib.sha256((ASSETS.parent.parent/'src/features/map/regional-vector/generator/forest.py').read_bytes()).hexdigest(),manifest['generatorSha256'])
  self.assertEqual(hashlib.sha256(raw).hexdigest(),manifest['runtimeSha256'])
  self.assertEqual(hashlib.sha256((ASSETS.parent.parent/'src/features/map/regional-vector/generator/roofs.py').read_bytes()).hexdigest(),manifest['roofGeneratorSha256'])
  self.assertEqual(encode(generate(json.loads(source))),raw)
  self.assertEqual(encode(generate(json.loads(source))),raw)
  self.assertLessEqual(len(raw)+(ASSETS/'seongsu-details.json').stat().st_size,2*1024**2)

 def test_actual_topology_and_variants(self):
  inputs=json.loads((ASSETS/'source/seongsu-input.json').read_text())['features']
  lookup={f['properties']['osmId']:(f['properties'],metric(shape(f['geometry']))) for f in inputs}
  excluded=unary_union([g.buffer(p['widthMeters']/2+1.8) if p['kind']=='road' else g.buffer(1.6)
                       for p,g in lookup.values() if p['kind'] in ('road','building','water')])
  crop=metric(box(*BOUNDS));variants=set();positions=set();counts={True:0,False:0}
  pack=json.loads((ASSETS/'seoul-forest-details-v2.json').read_text())
  for f in pack['features']:
   p=f['properties'];g=metric(shape(f['geometry']));origin=lookup[p['osmId']][1]
   self.assertTrue(g.is_valid)
   self.assertTrue(crop.buffer(.02).covers(g))
   if p['kind']=='plant':
    canopy=g.buffer(p['radius'])
    self.assertTrue(origin.covers(canopy));self.assertFalse(canopy.intersects(excluded))
    variants.add(p['variant']);counts[p['sparse']]+=1
    point=tuple(f['geometry']['coordinates']);self.assertNotIn(point,positions);positions.add(point)
   else:
    self.assertTrue(origin.buffer(.02).covers(g))
    if p['kind']=='green':self.assertLess(g.intersection(excluded).area,.01)
    if p['kind'].startswith('roof'):
     self.assertEqual(lookup[p['osmId']][0]['kind'],'building')
     self.assertTrue(origin.buffer(-1.2).covers(g))
  self.assertEqual(variants,{1,2,3})
  self.assertGreater(counts[True],100);self.assertGreater(counts[False],100)

 def test_continuous_cluster_field(self):
  for x in (-150,-75,0,75,150):
   self.assertLess(abs(noise(x-.0001,12)-noise(x+.0001,12)),.0001)
  samples=[noise(x,y) for x in range(-500,500,20) for y in range(-500,500,20)]
  self.assertTrue(any(v<.25 for v in samples));self.assertTrue(any(v>.7 for v in samples))

 def test_illustrated_roofs_preserve_l_t_u_and_courtyard(self):
  footprints=[box(0,0,24,14),
   Polygon([(0,0),(24,0),(24,8),(8,8),(8,22),(0,22)]),
   Polygon([(0,14),(8,14),(8,0),(16,0),(16,14),(24,14),(24,22),(0,22)]),
   Polygon([(0,0),(8,0),(8,14),(18,14),(18,0),(26,0),(26,24),(0,24)]),
   Polygon([(0,0),(32,0),(32,28),(0,28)],holes=[[(10,8),(22,8),(22,20),(10,20)]])]
  for footprint in footprints:
   inset=footprint.buffer(-1.25,join_style='mitre')
   result=illustrated_roof(inset,'way/42')
   self.assertTrue(result)
   self.assertEqual([(k,mapping(g),p) for k,g,p in result],
                    [(k,mapping(g),p) for k,g,p in illustrated_roof(inset,'way/42')])
   planes=[g for k,g,p in result if k=='roofplane']
   self.assertGreaterEqual(len({p['colour'] for k,g,p in result if k=='roofplane'}),2)
   self.assertGreater(unary_union(planes).area/inset.area,.98)
   for kind,g,props in result:
    self.assertTrue(g.is_valid)
    self.assertTrue(footprint.covers(g))
    self.assertFalse('roofType' in props)

 def test_tiny_and_invalid_roofs_are_omitted(self):
  self.assertEqual(illustrated_roof(box(0,0,2,2),'way/1'),[])
  self.assertEqual(illustrated_roof(Polygon([(0,0),(20,20),(20,0),(0,20)]),'way/1'),[])

if __name__=='__main__':unittest.main()
