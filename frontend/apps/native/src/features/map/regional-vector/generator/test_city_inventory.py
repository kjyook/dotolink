import json,tempfile,unittest
from pathlib import Path
from PIL import Image
from shapely.geometry import box,mapping,Polygon,MultiPolygon
from shapely.ops import transform
from city_inventory import write_inventory,verify_package,mask_pixels,encode,digest,PROJECT,entry_shape,read_regular
from city_geometry import expected_tiles
from city_codec import encode_city_v2,encoder_recipe
from city_sources import SOURCE_SHA256
from painted_regions import inverse
from raster_tiles import tile_bounds

class CityInventory(unittest.TestCase):
    def fixture(self,root):
        root=Path(root);z,x,y=19,447200,203000
        a,b,c,d=tile_bounds(z,x,y);step=c-a
        outer=box(a+.1*step,b-.1*step,a+4.1*step,b+3.1*step)
        hole=box(a+.2*step,b+.2*step,a+.4*step,b+.4*step)
        island=box(a+4.5*step,b+.2*step,a+4.8*step,b+.5*step)
        projected=MultiPolygon([Polygon(outer.exterior.coords,[hole.exterior.coords]),island])
        polygon=transform(inverse,projected)
        raw=encode({'type':'Feature','properties':{'region':'seoul-city'},'geometry':mapping(polygon)})
        (root/'municipal-mask.geojson').write_bytes(raw)
        profile=dict(id='seoul-city',bounds=list(polygon.bounds),maxzoom=19,maskSha256=digest(raw),attribution='© OpenStreetMap contributors · ODbL')
        projected=transform(PROJECT,polygon);entries=[]
        for zoom in range(14,20):
            for tile in expected_tiles(polygon,zoom):
                page=Image.new('RGBA',(512,512),'#96af75');page.putalpha(mask_pixels(projected,tile_bounds(*tile)))
                codec='jpeg' if len(entries)%2 else 'webp'
                data,mime=encode_city_v2(page,codec)
                key='base/tiles/'+'/'.join(map(str,tile));path=root/key;path.parent.mkdir(parents=True,exist_ok=True);path.write_bytes(data)
                entries.append(dict(key=key,tile=list(tile),width=512,height=512,sha256=digest(data),encodedBytes=len(data),contentType=mime))
        proof={'scope':'synthetic proof format fixture, not actual SDK evidence','storedSize':[512,512],
            'runtime':{'sdk':'MapLibre 6.26.0-pinpop.1','observedZooms':[16.4],'androidObserved':True,'result':'displayed'},
            'android':{'sdk':'MapLibre Native android-sdk-opengl 13.2.0','observedZooms':[16.4],'result':'displayed'}}
        proof_raw=encode(proof);(root/'encoding-proof.json').write_bytes(proof_raw)
        recipe=dict(method='painted-image-composition-world-grid-v2',sourceSnapshotSha256=SOURCE_SHA256,
            maskSha256=profile['maskSha256'],masterInputSha256='a'*64,logicalMasterSha256='b'*64,
            encoders=[encoder_recipe('jpeg'),encoder_recipe('webp')],encodingProofSha256=digest(proof_raw))
        write_inventory(root,profile,recipe,entries)
        return profile,recipe,entries

    def test_mixed_jpeg_webp_png_sparse_hole_island_coverage_and_identity(self):
        with tempfile.TemporaryDirectory() as root:
            profile,recipe,entries=self.fixture(root)
            self.assertEqual({e['contentType'] for e in entries},{'image/jpeg','image/webp','image/png'})
            result=verify_package(root,{profile['id']:profile})
            self.assertEqual(result['entryCount'],len(entries)+1)
            inventory=json.loads((Path(root)/'inventory.json').read_text())
            self.assertEqual(result['revision'],inventory['revision'])
            first=(Path(root)/'inventory.json').read_bytes()
            write_inventory(root,profile,recipe,reversed(entries))
            self.assertEqual((Path(root)/'inventory.json').read_bytes(),first)

    def test_missing_and_outside_cells_fail_even_when_inventory_is_self_consistent(self):
        with tempfile.TemporaryDirectory() as root:
            profile,recipe,entries=self.fixture(root)
            write_inventory(root,profile,recipe,entries[:-1])
            with self.assertRaisesRegex(ValueError,'missing-coverage'):verify_package(root,{profile['id']:profile})
            e=dict(entries[0],key='base/tiles/14/1/1',tile=[14,1,1])
            write_inventory(root,profile,recipe,[*entries,e])
            with self.assertRaisesRegex(ValueError,'outside-coverage'):verify_package(root,{profile['id']:profile})

    def test_alpha_hole_is_not_hidden_by_valid_hashes(self):
        with tempfile.TemporaryDirectory() as root:
            profile,recipe,entries=self.fixture(root)
            entry=next(e for e in entries if e['contentType']=='image/jpeg')
            page=Image.new('RGBA',(512,512),'green');page.putpixel((100,100),(0,0,0,0))
            raw,mime=encode_city_v2(page);(Path(root)/entry['key']).write_bytes(raw)
            entry.update(contentType=mime,sha256=digest(raw),encodedBytes=len(raw))
            write_inventory(root,profile,recipe,entries)
            with self.assertRaisesRegex(ValueError,'alpha-coverage'):verify_package(root,{profile['id']:profile})

    def test_tampered_shard_symlink_recipe_and_mime_are_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            profile,recipe,entries=self.fixture(root);root=Path(root)
            shard=root/'inventory/000000.json';before=shard.read_bytes();shard.write_bytes(before+b' ')
            with self.assertRaisesRegex(ValueError,'shard-digest'):verify_package(root,{profile['id']:profile})
            shard.write_bytes(before)
            original=root/entries[0]['key'];replacement=root/'same-bytes';original.rename(replacement);original.symlink_to(replacement)
            with self.assertRaisesRegex(ValueError,'symlink'):verify_package(root,{profile['id']:profile})
            original.unlink();replacement.rename(original)
            entry=entries[0];entry['contentType']='image/jpeg' if entry['contentType']!='image/jpeg' else 'image/webp'
            write_inventory(root,profile,recipe,entries)
            with self.assertRaisesRegex(ValueError,'signature'):verify_package(root,{profile['id']:profile})
            (root/'recipe.json').write_text('{}')
            with self.assertRaisesRegex(ValueError,'recipe-source-chain|revision-binding'):verify_package(root,{profile['id']:profile})

    def test_webp_cannot_be_selected_with_one_platform_unverified(self):
        with tempfile.TemporaryDirectory() as root:
            profile,recipe,entries=self.fixture(root);root=Path(root)
            proof=json.loads((root/'encoding-proof.json').read_text());proof['runtime']['androidObserved']=False
            raw=encode(proof);(root/'encoding-proof.json').write_bytes(raw);recipe['encodingProofSha256']=digest(raw)
            with self.assertRaisesRegex(ValueError,'platform-proof'):write_inventory(root,profile,recipe,entries)

    def test_regular_file_reader_rejects_root_symlink_and_invalid_paths(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory);actual=root/'actual';actual.mkdir();(actual/'file').write_bytes(b'ok')
            alias=root/'alias';alias.symlink_to(actual,target_is_directory=True)
            with self.assertRaisesRegex(ValueError,'symlink'):read_regular(alias,'file',16)
            for name in ['',None,'../actual/file','./file','/file','a//file']:
                with self.assertRaisesRegex(ValueError,'invalid-path'):read_regular(actual,name,16)

    def test_each_platform_requires_the_closed_display_success_value(self):
        with tempfile.TemporaryDirectory() as directory:
            profile,recipe,entries=self.fixture(directory);root=Path(directory)
            original=json.loads((root/'encoding-proof.json').read_text())
            for platform in ['runtime','android']:
                for value in ['failed','pending','unavailable','Pass',True,None,{}]:
                    with self.subTest(platform=platform,value=value):
                        proof=json.loads(json.dumps(original));proof[platform]['result']=value
                        raw=encode(proof);(root/'encoding-proof.json').write_bytes(raw)
                        recipe['encodingProofSha256']=digest(raw)
                        with self.assertRaisesRegex(ValueError,'platform-proof'):
                            write_inventory(root,profile,recipe,entries)
