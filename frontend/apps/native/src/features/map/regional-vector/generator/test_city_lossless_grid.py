import tempfile,unittest
from pathlib import Path
from PIL import Image
from city_export import master_encoding
from painted_regions import lower_window

class LosslessGrid(unittest.TestCase):
    def test_opaque_and_hidden_transparent_pixels_and_neighbor_filter_are_exact(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp);png=root/'png';webp=root/'webp'
            for y in range(4):
                for x in range(4):
                    image=Image.new('RGBA',(512,512))
                    image.putdata([((px+x*512)%256,(py+y*512)%256,(px*3+py*7)%256,0 if px<23 else 255) for py in range(512) for px in range(512)])
                    for directory,codec in [(png,'png'),(webp,'webp-lossless')]:
                        encoder=master_encoding(codec);path=directory/'2'/str(x)/f"{y}{encoder['suffix']}";path.parent.mkdir(parents=True,exist_ok=True)
                        image.save(path,encoder['format'],**encoder['options'])
                        with Image.open(path) as decoded:self.assertEqual(decoded.convert('RGBA').tobytes(),image.tobytes())
            self.assertEqual(lower_window(png,1,1,1).tobytes(),lower_window(webp,1,1,1,'.webp').tobytes())
            with self.assertRaisesRegex(ValueError,'format'):lower_window(webp,1,1,1,'.jpg')

if __name__=='__main__':unittest.main()
