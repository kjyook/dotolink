import tempfile, unittest, json, random, io
from pathlib import Path
from PIL import Image, ImageChops, ImageFile, ImageStat
from painted_regions import PaintedMaster, digest, tile_bounds, lower_window, pixel_mask, project, inverse, encode_city_tile, encode

class PaintedRegions(unittest.TestCase):
    def fixture(self, root):
        z,x,y=19,447200,203000
        a,b,c,d=tile_bounds(z,x,y); extent=[a,b,c+(c-a),d]
        image=Image.new('RGB',(1024,512))
        image.putdata([(i%251,(i//1024)%251,100) for i in range(1024*512)])
        path=Path(root)/'painted.png';image.save(path)
        source=dict(file=path.name,sha256=digest(path.read_bytes()),size=list(image.size),mercatorBounds=extent)
        panels=[dict(source,coreBounds=[a,b,c,d]),dict(source,coreBounds=[c,b,extent[2],d])]
        return z,x,y,extent,image,panels
    def test_world_windows_join_exactly_and_preserve_input_detail(self):
        with tempfile.TemporaryDirectory() as root:
            z,x,y,extent,image,panels=self.fixture(root);master=PaintedMaster(root,extent,panels)
            joined=Image.new('RGBA',(1024,512))
            for col in range(2):joined.paste(master.window(tile_bounds(z,x+col,y),(512,512)),(col*512,0))
            expected=master.window(extent,(1024,512))
            self.assertLessEqual(max(n for channel in ImageChops.difference(joined,expected).getextrema() for n in channel),1)
            self.assertEqual(expected.getchannel('A').getextrema(),(255,255))
            ta,tb,tc,td=tile_bounds(z,x-1,y)
            self.assertEqual(master.window([ta,tb,tc,td],(512,512)).getchannel('A').getextrema(),(0,0))
            lon,lat=inverse(extent[0],extent[1]); mx,my=project(lon,lat)
            self.assertAlmostEqual(mx,extent[0],places=7);self.assertAlmostEqual(my,extent[1],places=7)
    def test_gap_overlap_bad_digest_and_source_alpha_hole_are_rejected(self):
        with tempfile.TemporaryDirectory() as root:
            z,x,y,extent,image,panels=self.fixture(root)
            with self.assertRaisesRegex(ValueError,'gap'):PaintedMaster(root,extent,panels[:1])
            with self.assertRaisesRegex(ValueError,'overlap'):PaintedMaster(root,extent,panels+[panels[0]])
            wrong=[dict(p,sha256='0'*64) for p in panels]
            with self.assertRaisesRegex(ValueError,'digest'):PaintedMaster(root,extent,wrong)
            rgba=image.convert('RGBA');rgba.putpixel((600,200),(0,0,0,0));p=Path(root)/'painted.png';rgba.save(p)
            with self.assertRaisesRegex(ValueError,'alpha-hole'):PaintedMaster(root,extent,[dict(e,sha256=digest(p.read_bytes())) for e in panels])
    def test_whole_repair_crosses_panel_boundary_before_xyz_slicing(self):
        with tempfile.TemporaryDirectory() as root:
            z,x,y,extent,image,panels=self.fixture(root)
            p=Path(root)/'repair.png';Image.new('RGB',(100,100),'orange').save(p)
            a,b,c,d=extent;middle=(a+c)/2
            repair=dict(file=p.name,sha256=digest(p.read_bytes()),size=[100,100],mercatorBounds=[middle-(c-a)/8,b,middle+(c-a)/8,d])
            master=PaintedMaster(root,extent,panels,[repair])
            left=master.window(tile_bounds(z,x,y),(512,512));right=master.window(tile_bounds(z,x+1,y),(512,512))
            self.assertEqual(left.getpixel((511,256)),right.getpixel((0,256)))
            self.assertEqual(left.getpixel((511,256)),(255,165,0,255))
    def test_lower_zoom_reads_lossless_neighbor_master_and_clips_only_after_filtering(self):
        with tempfile.TemporaryDirectory() as root:
            root=Path(root);z,x,y=18,10,12
            native=Image.new('RGBA',(1040,1040))
            native.putdata([(i%253,(i//1040)%253,90,255) for i in range(1040**2)])
            left=x*1024-8;top=y*1024-8
            for row in range(top//512,(top+1039)//512+1):
                for col in range(left//512,(left+1039)//512+1):
                    p=root/str(z+1)/str(col)/f'{row}.png';p.parent.mkdir(parents=True,exist_ok=True)
                    native.crop((col*512-left,row*512-top,(col+1)*512-left,(row+1)*512-top)).save(p)
            expected=native.resize((512,512),Image.Resampling.LANCZOS,box=(8,8,1032,1032))
            actual=lower_window(root,z,x,y)
            self.assertEqual(ImageChops.difference(actual,expected).getbbox(),None)
            mask=pixel_mask([0,0,1,1],[-1,0,1,1],(512,512));self.assertEqual(mask.getpixel((0,0)),0);self.assertEqual(mask.getpixel((511,0)),255)
    def test_high_detail_optimized_jpeg_has_bounded_buffer_and_restores_global(self):
        before=ImageFile.MAXBLOCK
        image=Image.frombytes('RGB',(512,512),random.Random(27).randbytes(512*512*3)).convert('RGBA')
        raw,mime=encode_city_tile(image)
        self.assertEqual(mime,'image/jpeg')
        self.assertGreater(len(raw),512*512)
        with Image.open(io.BytesIO(raw)) as decoded:
            self.assertEqual(decoded.size,(512,512));decoded.load()
        self.assertEqual(ImageFile.MAXBLOCK,before)
    def test_serialized_inventory_can_recompute_protected_revision_binding(self):
        from raster_tiles import bind_revision
        provenance={'method':'painted','profile':{'id':'busan-seomyeon-jeonpo','bounds':[129.046,35.146,129.075,35.168]},'source':{'file':'source.json','sha256':'a'*64}}
        entries=[{'key':'base/tiles/14/1/2','tile':[14,1,2],'encodedBytes':3,'sha256':'b'*64,'contentType':'image/jpeg'}]
        bound,revision=bind_revision(provenance,entries)
        decoded=json.loads(encode({'provenance':bound,'entries':entries,'revision':revision}))
        reconstructed,actual=bind_revision({k:v for k,v in decoded['provenance'].items() if k!='encodedTilesSha256'},decoded['entries'])
        self.assertEqual(actual,decoded['revision']);self.assertEqual(reconstructed,decoded['provenance'])

    def test_reduction_removes_subpixel_stripe_alias_without_blurring_native_detail(self):
        with tempfile.TemporaryDirectory() as root:
            # Each three-pixel period averages to 85. Fixed-support bicubic
            # picks individual stripes at this reduction and fails the mean.
            image=Image.new('RGB',(1536,96))
            image.putdata([(255 if x%3==0 else 0,)*3 for y in range(96) for x in range(1536)])
            path=Path(root)/'stripes.png';image.save(path)
            panel=dict(file=path.name,sha256=digest(path.read_bytes()),size=list(image.size),mercatorBounds=[0,0,1536,96],coreBounds=[0,0,1536,96])
            master=PaintedMaster(root,[0,0,1536,96],[panel])
            reduced=master.window([0,0,1536,96],(512,32)).convert('RGB').crop((4,4,508,28))
            stats=ImageStat.Stat(reduced)
            self.assertLess(abs(stats.mean[0]-85),1)
            self.assertLess(stats.stddev[0],1)
            native=master.window([0,0,1536,96],image.size).convert('RGB')
            self.assertEqual(ImageChops.difference(native,image).getbbox(),None)

    def test_fractional_shrinking_windows_share_the_same_global_pixel_centers(self):
        with tempfile.TemporaryDirectory() as root:
            _,_,_,extent,image,panels=self.fixture(root)
            master=PaintedMaster(root,extent,panels)
            a,b,c,d=extent;dx=(c-a)/1024;dy=(d-b)/512
            extent=[a+.37*dx,b+.23*dy,c-.37*dx,d-.23*dy]
            a,b,c,d=extent;middle=(a+c)/2
            whole=master.window(extent,(256,128))
            joined=Image.new('RGBA',whole.size)
            joined.paste(master.window([a,b,middle,d],(128,128)),(0,0))
            joined.paste(master.window([middle,b,c,d],(128,128)),(128,0))
            delta=ImageChops.difference(whole.convert('RGB'),joined.convert('RGB'))
            self.assertLessEqual(max(high for low,high in delta.getextrema()),1)

    def test_palette_and_rgb_transparency_are_not_promoted_to_painted_pixels(self):
        with tempfile.TemporaryDirectory() as root:
            for mode in ['P','RGB']:
                with self.subTest(mode=mode):
                    image=Image.new(mode,(16,16),1 if mode=='P' else (40,80,60))
                    if mode=='P':image.putpalette([0,0,0,40,80,60]+[0]*762)
                    image.putpixel((5,5),0 if mode=='P' else (0,0,0))
                    path=Path(root)/'painted.png';image.save(path,transparency=0 if mode=='P' else (0,0,0))
                    panel=dict(file=path.name,sha256=digest(path.read_bytes()),size=[16,16],mercatorBounds=[0,0,16,16],coreBounds=[0,0,16,16])
                    with self.assertRaisesRegex(ValueError,'alpha-hole'):PaintedMaster(root,[0,0,16,16],[panel])
