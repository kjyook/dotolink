import io,unittest
from PIL import Image
from city_codec import encode_city_v2,validate_tile,encoder_recipe

class CityCodec(unittest.TestCase):
    def test_all_v2_formats_decode_at_the_same_size(self):
        page=Image.new('RGBA',(512,512),'#a0b377')
        for codec,mime in [('jpeg','image/jpeg'),('webp','image/webp'),('png','image/png')]:
            with self.subTest(codec=codec):
                raw,actual=encode_city_v2(page,codec,90)
                self.assertEqual(actual,mime)
                self.assertEqual(validate_tile(raw,mime).size,(512,512))
                self.assertEqual(encoder_recipe(codec,90)['storedSize'],[512,512])

    def test_boundary_alpha_is_lossless_png_for_every_encoding_choice(self):
        page=Image.new('RGBA',(512,512),'#92a46c');page.putpixel((123,56),(0,0,0,0))
        for codec in ['jpeg','webp','png']:
            raw,mime=encode_city_v2(page,codec,90)
            self.assertEqual(mime,'image/png')
            self.assertEqual(validate_tile(raw,mime).getchannel('A').tobytes(),page.getchannel('A').tobytes())

    def test_mime_truncation_dimensions_animation_and_alpha_fail(self):
        raw,mime=encode_city_v2(Image.new('RGBA',(512,512),'green'))
        for changed,declared in [(raw,'image/jpeg'),(raw[:35],mime),(b'RIFF'+b'0'*40,mime)]:
            with self.assertRaises(ValueError):validate_tile(changed,declared)
        for size in [(256,512),(512,513)]:
            out=io.BytesIO();Image.new('RGB',size).save(out,'WEBP')
            with self.assertRaises(ValueError):validate_tile(out.getvalue(),mime)
        out=io.BytesIO();Image.new('RGBA',(512,512),(255,0,0,100)).save(out,'WEBP')
        with self.assertRaisesRegex(ValueError,'nonopaque'):validate_tile(out.getvalue(),mime)
        out=io.BytesIO();Image.new('RGB',(512,512),'red').save(out,'WEBP',save_all=True,append_images=[Image.new('RGB',(512,512),'blue')],duration=100,loop=0)
        with self.assertRaisesRegex(ValueError,'animation'):validate_tile(out.getvalue(),mime)
        jpeg,_=encode_city_v2(Image.new('RGBA',(512,512),'green'),'jpeg')
        with self.assertRaisesRegex(ValueError,'decode'):validate_tile(jpeg[:-40],'image/jpeg')

    def test_quality_is_closed_and_recorded(self):
        for quality in [89,97,90.5,True]:
            with self.assertRaisesRegex(ValueError,'encoding'):encoder_recipe('webp',quality)
        recipe=encoder_recipe('webp',90)
        self.assertEqual(recipe['quality'],90);self.assertTrue(recipe['pillow']);self.assertTrue(recipe['library'])

    def test_png_requires_complete_crc_checked_chunks_and_terminal_iend(self):
        raw,mime=encode_city_v2(Image.new('RGBA',(512,512),(90,120,70,128)))
        for count in [1,4,8,12]:
            with self.assertRaisesRegex(ValueError,'png-incomplete'):validate_tile(raw[:-count],mime)
        changed=bytearray(raw);changed[-1]^=1
        with self.assertRaisesRegex(ValueError,'png-crc'):validate_tile(bytes(changed),mime)
        changed=bytearray(raw);changed[45]^=1
        with self.assertRaisesRegex(ValueError,'png-crc'):validate_tile(bytes(changed),mime)
        with self.assertRaisesRegex(ValueError,'png-terminal'):validate_tile(raw+b'junk',mime)
