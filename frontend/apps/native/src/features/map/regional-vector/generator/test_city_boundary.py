import copy,tempfile,unittest
from pathlib import Path
from PIL import Image,ImageChops
from city_boundary import protected_boundary_repairs
from painted_regions import PaintedMaster,boundary_mask,digest

class BoundaryRepairs(unittest.TestCase):
    def fixture(self,root):
        def entry(name,bounds,color,size=(120,120),core=None):
            p=root/name;Image.new('RGB',size,color).save(p)
            value={'file':name,'sha256':digest(p.read_bytes()),'size':list(size),'mercatorBounds':bounds}
            if core:value['coreBounds']=core
            return value
        base=entry('base.png',[0,0,100,100],'green');focus=entry('focus.png',[40,40,60,60],'yellow')
        panel=entry('panel.png',[-10,90,110,210],'blue',core=[0,100,100,200])
        repair=entry('repair.png',[0,70,100,130],'red',(200,120))
        repair.update(guide=base,prompt=focus,neighborPanel='panel.png',protectedEdge='north')
        return {'region':'seoul-city','panels':[panel],'boundaryRepairs':[repair]},[base,focus]

    def test_edge_repair_cannot_replace_protected_interior_or_focus(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);manifest,protected=self.fixture(root)
            repairs=protected_boundary_repairs(root,manifest,protected)
            self.assertEqual(repairs[0]['coreBounds'],[0,90,100,130])
            panels=[dict(protected[0],coreBounds=[0,0,100,100]),manifest['panels'][0]]
            master=PaintedMaster(root,[0,0,100,200],panels,[protected[0],*repairs,protected[1]])
            page=master.window([0,0,100,200],(100,200))
            self.assertEqual(page.getpixel((50,120)),(0,128,0,255))
            self.assertEqual(page.getpixel((50,150)),(255,255,0,255))
            self.assertGreater(page.getpixel((50,100))[0],200)
            self.assertEqual(page.getpixel((50,60)),(0,0,255,255))

    def test_bad_boundary_identity_density_and_focus_overlap_are_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);manifest,protected=self.fixture(root)
            for field,value in [('neighborPanel','missing'),('protectedEdge','interior'),('size',[20,12]),('mercatorBounds',[0,110,100,130])]:
                bad=copy.deepcopy(manifest);bad['boundaryRepairs'][0][field]=value
                with self.assertRaises(ValueError):protected_boundary_repairs(root,bad,protected)
            protected[1]['mercatorBounds']=[40,94,60,98]
            with self.assertRaisesRegex(ValueError,'focus-intersection'):protected_boundary_repairs(root,manifest,protected)

    def test_feather_has_same_pixels_at_neighbor_tile_boundaries(self):
        blend={'axis':'y','line':50,'negative':15,'positive':30,'span':[0,100],'endFade':10}
        full=boundary_mask(blend,[0,0,100,100],(1024,512))
        for x in (0,1):
            piece=boundary_mask(blend,[x*50,0,(x+1)*50,100],(512,512))
            self.assertIsNone(ImageChops.difference(piece,full.crop((x*512,0,(x+1)*512,512))).getbbox())

    def test_whole_object_repair_owns_interior_without_double_exposure(self):
        with tempfile.TemporaryDirectory() as tmp:
            root=Path(tmp);manifest,protected=self.fixture(root)
            repair=manifest['boundaryRepairs'][0]
            repair['boundaryBlend']={'axis':'y','line':100,'negative':30,'positive':30,'span':[0,100],'endFade':5,'edgeFade':5}
            panels=[dict(protected[0],coreBounds=[0,0,100,100]),manifest['panels'][0]]
            master=PaintedMaster(root,[0,0,100,200],panels,[repair])
            page=master.window([0,0,100,200],(100,200))
            self.assertEqual(page.getpixel((50,80)),(255,0,0,255))
            self.assertEqual(page.getpixel((50,120)),(255,0,0,255))
            self.assertEqual(page.getpixel((50,60)),(0,0,255,255))
            self.assertEqual(page.getpixel((50,140)),(0,128,0,255))

    def test_edge_only_feather_remains_world_aligned_and_validated(self):
        blend={'axis':'x','line':50,'negative':20,'positive':30,'span':[0,100],'endFade':4,'edgeFade':5}
        full=boundary_mask(blend,[0,0,100,100],(1024,1024))
        for x in (0,1):
            for y in (0,1):
                piece=boundary_mask(blend,[x*50,y*50,(x+1)*50,(y+1)*50],(512,512))
                crop=full.crop((x*512,(1-y)*512,(x+1)*512,(2-y)*512))
                self.assertIsNone(ImageChops.difference(piece,crop).getbbox())
        for value in (None,0,-1,21,float('inf'),True):
            with self.assertRaisesRegex(ValueError,'invalid-boundary-blend'):
                boundary_mask({**blend,'edgeFade':value},[0,0,100,100],(100,100))

if __name__=='__main__':unittest.main()
