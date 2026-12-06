"""Exact packaging/georeference audit; does not certify drawn building pixels."""
import io,json,math,unittest
from PIL import Image
from art_pages import ROOT,ASSETS,export,digest,R
class ArtPagesAudit(unittest.TestCase):
 def test_deterministic_files_and_provenance(self):
  files=export();self.assertEqual(files,export())
  for name,raw in files.items():self.assertEqual(raw,(ROOT/name).read_bytes())
  m=json.loads(files['manifest.json'])
  for field,path in [('sourceSnapshotSha256',ASSETS/'source/seongsu-input.json'),('guideSha256',ROOT/'source/guide.png'),('artworkSha256',ROOT/'source/artwork.png')]:self.assertEqual(m[field],digest(path.read_bytes()))
  for e in m['entries']:
   raw=files[e['file']];im=Image.open(io.BytesIO(raw));self.assertEqual(im.size,(e['width'],e['height']));self.assertEqual(digest(raw),e['sha256']);self.assertEqual(len(raw),e['encodedBytes'])
  self.assertLessEqual(sum(e['encodedBytes'] for e in m['entries']),12*1024**2)
  self.assertLessEqual(sum(e['width']*e['height']*4 for e in m['entries']),20*1024**2)
 def test_detail_reassembly_and_shared_mercator_edges(self):
  m=json.loads((ROOT/'manifest.json').read_text());original=Image.open(ROOT/'source/artwork.png').convert('RGB');assembled=Image.new('RGB',original.size)
  for e in m['entries'][1:]:assembled.paste(Image.open(ROOT/e['file']),tuple(e['crop'][:2]))
  self.assertEqual(assembled.tobytes(),original.tobytes())
  nw,ne,sw,se=m['entries'][1:]
  self.assertEqual(nw['corners'][1:], [ne['corners'][0],ne['corners'][3],sw['corners'][0]])
  self.assertEqual(nw['corners'][2],se['corners'][0]);self.assertEqual(ne['corners'][2],se['corners'][1]);self.assertEqual(sw['corners'][2],se['corners'][3])
  # Ground scale at center, not a 200 projected-metre square (~159m on ground).
  x0,y0,x1,y1=m['mercatorBounds'];c=math.cos(math.radians(m['center'][1]))
  self.assertAlmostEqual((x1-x0)*c,200,places=6);self.assertAlmostEqual((y1-y0)*c,200,places=6)
  for e in m['entries']:
   for (lon,lat),(px,py) in zip(e['corners'],[(e['crop'][0],e['crop'][1]),(e['crop'][2],e['crop'][1]),(e['crop'][2],e['crop'][3]),(e['crop'][0],e['crop'][3])]):
    self.assertAlmostEqual(R*math.radians(lon),x0+(x1-x0)*px/original.width,places=6)
    self.assertAlmostEqual(R*math.log(math.tan(math.pi/4+math.radians(lat)/2)),y1-(y1-y0)*py/original.height,places=6)
if __name__=='__main__':unittest.main()
