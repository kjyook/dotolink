import tempfile,unittest,zipfile,json
from pathlib import Path
from city_package import package_city,verify_zip,delivery_budget,RESERVE
from unittest.mock import patch
from types import SimpleNamespace
import test_city_inventory as inventory_fixture

class CityPackage(unittest.TestCase):
    def setUp(self):
        # Tiny synthetic fixtures must not depend on the developer disk reserve.
        # Dedicated budget tests override this; production limits remain unchanged.
        disk=patch('city_package.shutil.disk_usage',return_value=SimpleNamespace(free=100*1024**3))
        disk.start();self.addCleanup(disk.stop)

    def test_root_and_shard_zips_restore_the_exact_verified_object_union(self):
        with tempfile.TemporaryDirectory() as root,tempfile.TemporaryDirectory() as destination:
            profile,_,entries=inventory_fixture.CityInventory().fixture(root)
            receipt=package_city(root,destination,{profile['id']:profile})
            names=[]
            for package in receipt['packages']:
                with zipfile.ZipFile(Path(destination)/package['file']) as archive:names.extend(n for n in archive.namelist() if n.startswith('base/'))
            self.assertEqual(set(names),{e['key'] for e in entries}|{'base/tilejson.json'})
            self.assertEqual(len(names),len(entries)+1)
            with zipfile.ZipFile(Path(destination)/receipt['rootZip']['file']) as archive:
                self.assertIn('DEPLOYMENT.md',archive.namelist())
                self.assertEqual(archive.read('inventory.json'),(Path(root)/'inventory.json').read_bytes())
                self.assertEqual(json.loads(archive.read('packages.json'))['revision'],receipt['revision'])
            path=Path(destination)/receipt['packages'][0]['file']
            with self.assertRaisesRegex(ValueError,'member-set'):verify_zip(path,{})

    def test_delivery_overhead_cannot_spend_the_storage_reserve(self):
        with tempfile.TemporaryDirectory() as root,tempfile.TemporaryDirectory() as destination:
            profile,_,_=inventory_fixture.CityInventory().fixture(root)
            inventory=json.loads((Path(root)/'inventory.json').read_bytes())
            budget=delivery_budget(inventory)
            with patch('city_package.shutil.disk_usage',return_value=SimpleNamespace(free=RESERVE+budget-1)):
                with self.assertRaisesRegex(ValueError,'storage-reserve'):package_city(root,destination,{profile['id']:profile})
            self.assertEqual(list(Path(destination).iterdir()),[])
            with patch('city_package.shutil.disk_usage',return_value=SimpleNamespace(free=RESERVE+budget)):
                package_city(root,destination,{profile['id']:profile})
            self.assertLessEqual(sum(p.stat().st_size for p in Path(destination).iterdir()),budget)
            # City-scale headers alone exceed the former fixed 32MiB margin.
            large=dict(inventory,entryCount=695749,encodedBytes=40*1024**3,
                shards=[{'bytes':1024**2} for _ in range(170)])
            self.assertGreater(delivery_budget(large)-large['encodedBytes'],32*1024**2)
