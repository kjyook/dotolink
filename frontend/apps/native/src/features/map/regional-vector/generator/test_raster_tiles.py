import io, math, unittest
from PIL import Image, ImageChops, ImageStat
from raster_tiles import WORLD, tile_bounds, coverage, sample, encode_tile, bind_revision, digest

class RasterTiles(unittest.TestCase):
    def test_downsampling_averages_subpixel_texture_instead_of_aliasing(self):
        z,x,y=14,8000,6000
        bounds=tile_bounds(z,x,y)
        # Six source pixels per output pixel, with a 2:1 light/dark texture.
        # Correct minification preserves the area mean (170), not sample phase.
        strip=Image.new('L',(3072,1))
        strip.putdata([255 if i%3 else 0 for i in range(3072)])
        image=strip.resize((3072,512)).convert('RGBA')
        page=sample(image,bounds,bounds,z,x,y).convert('L').crop((8,8,504,504))
        self.assertLess(abs(ImageStat.Stat(page).mean[0]-170),1)
        self.assertLess(ImageStat.Stat(page).stddev[0],1)

    def test_reduced_adjacent_tiles_share_filter_context(self):
        z,x,y=14,8000,6000;a,b,c,d=tile_bounds(z,x,y);step=c-a
        bounds=[a,b,c+step,d]
        image=Image.new('RGBA',(3072,1536))
        # Fine texture and a diagonal feature cross the future tile cut.
        image.putdata([((i%3072)%251,(i//3072)%241,
                        255 if abs(i%3072-2*(i//3072))<7 else 40,255)
                       for i in range(3072*1536)])
        joined=Image.new('RGBA',(1024,512))
        joined.paste(sample(image,bounds,bounds,z,x,y),(0,0))
        joined.paste(sample(image,bounds,bounds,z,x+1,y),(512,0))
        expected=image.resize((1024,512),Image.Resampling.LANCZOS)
        error=ImageChops.difference(joined,expected)
        self.assertLessEqual(max(v for channel in error.getextrema() for v in channel),1)

    def test_outer_master_edge_has_no_dark_fringe_or_opaque_gap(self):
        z,x,y=14,8000,6000;a,b,c,d=tile_bounds(z,x,y)
        bounds=[a+(c-a)/4,b,c,d]
        image=Image.new('RGBA',(1536,2048),(190,170,100,255))
        page=sample(image,bounds,bounds,z,x,y)
        self.assertEqual(page.getpixel((127,256))[3],0)
        self.assertEqual(page.getpixel((128,256)),(190,170,100,255))
        self.assertEqual(page.getpixel((511,256)),(190,170,100,255))

    def test_revision_changes_with_actual_encoder_output(self):
        page=Image.new('RGBA',(512,512),(80,100,120,255))
        raw,mime=encode_tile(page)
        entry=dict(key='base/tiles/18/1/1',sha256=digest(raw),encodedBytes=len(raw),contentType=mime)
        provenance=dict(master='fixed',encoder='fixed')
        _,revision=bind_revision(provenance,[entry])
        self.assertEqual(bind_revision(provenance,[entry])[1],revision)
        changed=dict(entry,sha256=digest(raw+b'changed encoder output'))
        self.assertNotEqual(bind_revision(provenance,[changed])[1],revision)
        self.assertNotEqual(bind_revision(dict(provenance,encoder='different'),[entry])[1],revision)
        self.assertNotIn('encodedTilesSha256',provenance)

    def test_xyz_coverage_parents_and_world_alignment(self):
        b=[-10,-20,25,30]
        for z in range(14,20):
            cells=coverage(b,z);seen=set(cells);self.assertEqual(len(seen),len(cells))
            for _,x,y in cells:
                a,c,d,e=tile_bounds(z,x,y)
                self.assertAlmostEqual(d-a,2*WORLD/2**z)
                self.assertEqual(tile_bounds(z,x+1,y)[0],d)
                self.assertEqual(tile_bounds(z,x,y+1)[3],c)
                if z>14:self.assertIn((z-1,x//2,y//2),set(coverage(b,z-1)))
        self.assertLessEqual(2*WORLD/(2**19*512),2*WORLD/(2**18*760))

    def test_single_master_sampling_across_cut_and_transparent_extent(self):
        z,x,y=14,8000,6000;a,b,c,d=tile_bounds(z,x,y);step=c-a
        bounds=[a,b-step,c+step,d]
        image=Image.new('RGBA',(1024,1024))
        image.putdata([(i%256,(i//1024)%256,80,255) for i in range(1024**2)])
        left=sample(image,bounds,bounds,z,x,y);right=sample(image,bounds,bounds,z,x+1,y)
        expected=image.transform((1024,512),Image.Transform.EXTENT,(0,0,1024,512),Image.Resampling.BICUBIC)
        joined=Image.new('RGBA',(1024,512));joined.paste(left,(0,0));joined.paste(right,(512,0))
        self.assertLessEqual(max(n for channel in ImageChops.difference(joined,expected).getextrema() for n in channel),1)
        cropped=sample(image,bounds,[a+step/2,b,c,d],z,x,y)
        self.assertEqual(cropped.getpixel((0,0))[3],0);self.assertEqual(cropped.getpixel((511,0))[3],255)
        raw,mime=encode_tile(cropped);self.assertEqual(mime,'image/png')
        self.assertEqual(Image.open(io.BytesIO(raw)).tobytes(),cropped.tobytes())
        self.assertEqual(encode_tile(cropped),(raw,mime))
        self.assertEqual(encode_tile(left)[1],'image/jpeg')
