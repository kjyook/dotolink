from types import SimpleNamespace
import json,tempfile,unittest
from pathlib import Path
from unittest.mock import patch
from PIL import Image
from shapely.ops import transform
from city_inventory import PROFILES,mask_for,mask_pixels,PROJECT
from city_export import export_city,protected_inputs
from painted_regions import PaintedMaster,mercator,digest,ASSETS
import test_city_inventory as inventory_fixture

class CityExport(unittest.TestCase):
    def setUp(self):
        # Tiny synthetic fixtures must not depend on the developer disk reserve.
        # Dedicated budget tests override this; production limits remain unchanged.
        disk=patch('city_export.shutil.disk_usage',return_value=SimpleNamespace(free=100*1024**3))
        disk.start();self.addCleanup(disk.stop)

    def test_actual_sparse_export_and_resume_from_same_master(self):
        self.export_and_resume("png")

    def test_lossless_webp_grid_exports_and_restores_identical_tiles(self):
        self.export_and_resume("webp-lossless")

    def export_and_resume(self,master_codec):
        with tempfile.TemporaryDirectory() as source,tempfile.TemporaryDirectory() as output:
            source=Path(source);output=Path(output)
            profile,_,_=inventory_fixture.CityInventory().fixture(source)
            polygon=mask_for(source,profile);projected=transform(PROJECT,polygon);bounds=list(projected.bounds)
            image=Image.new('RGB',(2048,1536),'#a6b577');path=source/'painting.png';image.save(path)
            panel={'file':path.name,'sha256':digest(path.read_bytes()),'size':list(image.size),'mercatorBounds':bounds,'coreBounds':bounds}
            master=PaintedMaster(source,bounds,[panel],territory=projected,coverage_mask=lambda extent,size:mask_pixels(projected,extent,size))
            # Source acquisition is independently tested; here only the actual
            # exporter/sampler/encoder/full-package verifier run on a small mask.
            with patch('city_export.load_city_master',return_value=(profile,{},master,polygon,'a'*64)),patch.dict(PROFILES,{profile['id']:profile}):
                result=export_city(source,output,master_codec=master_codec)
                suffix='webp' if master_codec=='webp-lossless' else 'png'
                self.assertTrue(list((source/'master-grid').glob('**/*.'+suffix)))
                before={str(p):p.stat().st_mtime_ns for p in output.glob('base/tiles/*/*/*')}
                again=export_city(source,output,master_codec=master_codec)
                self.assertEqual(again,result)
                self.assertEqual({str(p):p.stat().st_mtime_ns for p in output.glob('base/tiles/*/*/*')},before)
                with tempfile.TemporaryDirectory() as replacement, patch.object(master,'window',side_effect=AssertionError('must restore the verified lossless grid')):
                    rebuilt=export_city(source,Path(replacement),master_codec=master_codec)
                    self.assertEqual(rebuilt,result)
                    self.assertEqual((Path(replacement)/'inventory.json').read_bytes(),(output/'inventory.json').read_bytes())
                    for original in output.glob('base/tiles/*/*/*'):
                        self.assertEqual((Path(replacement)/original.relative_to(output)).read_bytes(),original.read_bytes())
                    missing=next(output.glob('base/tiles/*/*/*'));before_missing=missing.read_bytes();missing.unlink()
                    self.assertEqual(export_city(source,output,master_codec=master_codec),result)
                    self.assertEqual(missing.read_bytes(),before_missing)
                one=next(output.glob('base/tiles/*/*/*'));one.write_bytes(b'corrupt')
                with self.assertRaisesRegex(ValueError,'checkpoint-corrupt'):export_city(source,output,master_codec=master_codec)

    def test_protected_metadata_uses_real_original_pixel_sizes(self):
        expected=json.loads((ASSETS/'illustrated-regions/seoul-city/protected-seongsu.json').read_bytes())
        paths={'base':ASSETS/'illustrated-region/source/master-artwork.jpg','focus':ASSETS/'illustrated-200m/source/artwork.png'}
        with patch.object(Image,'MAX_IMAGE_PIXELS',250000000):
            for role,path in paths.items():
                with Image.open(path) as image:self.assertEqual(list(image.size),expected[role]['size'])

    def test_seoul_cannot_drop_shift_or_clip_protected_inputs(self):
        with tempfile.TemporaryDirectory() as root:
            with self.assertRaisesRegex(ValueError,'missing'):protected_inputs(root,{}, {'id':'seoul-city'})
            with self.assertRaisesRegex(ValueError,'changed'):protected_inputs(root,{'protectedSeongsu':{'base':{},'focus':{}}},{'id':'seoul-city'})
            self.assertEqual(protected_inputs(root,{}, {'id':'daegu-city'}),[])
