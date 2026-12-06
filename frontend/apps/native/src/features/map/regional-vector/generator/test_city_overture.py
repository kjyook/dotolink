from types import SimpleNamespace
import io,json,tempfile,time,unittest
from pathlib import Path
from unittest.mock import Mock,patch
from urllib.parse import urlencode
import pyarrow as pa
import pyarrow.parquet as pq
from city_overture import PREFIX,parse_listing,valid_key,SourceStore,RangeFile,matching_groups

KEY=PREFIX+'part-00000-test-c000.zstd.parquet'
ETAG='"abcdef-1"'

class OvertureSources(unittest.TestCase):
    def setUp(self):
        # Tiny synthetic fixtures must not depend on the developer disk reserve.
        # Dedicated budget tests override this; production limits remain unchanged.
        disk=patch('city_overture.shutil.disk_usage',return_value=SimpleNamespace(free=100*1024**3))
        disk.start();self.addCleanup(disk.stop)

    def test_listing_is_fixed_to_approved_release_and_regular_parts(self):
        raw=(f'<ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/"><Name>overturemaps-us-west-2</Name><Prefix>{PREFIX}</Prefix><IsTruncated>false</IsTruncated><Contents><Key>{KEY}</Key><Size>100</Size><ETag>&quot;abcdef-1&quot;</ETag></Contents></ListBucketResult>').encode()
        rows,token=parse_listing(raw);self.assertEqual(rows,[{'key':KEY,'bytes':100,'etag':ETAG}]);self.assertIsNone(token)
        for key in [KEY.replace('2026-09-23.1','latest'),PREFIX+'../secret.parquet',KEY+'?x=1']:
            with self.assertRaises(ValueError):valid_key(key)
        with self.assertRaises(ValueError):parse_listing(b'<!DOCTYPE x>'+raw)
        with self.assertRaises(ValueError):parse_listing(raw.replace(b'false',b'true'))

    def test_range_cache_binds_etag_offset_and_exact_source_bytes(self):
        payload=b'PAR1-testdata';body=io.BytesIO(payload)
        response=Mock(status=206);response.read1.side_effect=body.read
        headers={'Content-Length':str(len(payload)),'Content-Range':'bytes 10-22/100','ETag':ETAG}
        response.getheader.side_effect=lambda key,default=None:headers.get(key,default)
        connection=Mock();connection.getresponse.return_value=response
        with tempfile.TemporaryDirectory() as temp,patch('city_overture.PublicConnection',return_value=connection) as network:
            with SourceStore(temp) as store:
                result=store.get('/'+KEY,len(payload),time.monotonic()+30,(10,22,100),ETAG)
                self.assertEqual(result,payload)
                self.assertEqual(store.get('/'+KEY,len(payload),time.monotonic()+30,(10,22,100),ETAG),payload)
                self.assertEqual(network.call_count,1)
                connection.request.assert_called_once()
                self.assertEqual(connection.request.call_args.kwargs['headers']['If-Match'],ETAG)
                raw=next((store.root/'ranges').glob('*.bin'));raw.write_bytes(b'changed')
                with self.assertRaisesRegex(ValueError,'source-changed'):store.get('/'+KEY,len(payload),time.monotonic()+30,(10,22,100),ETAG)

    def test_chunked_listing_is_bounded_without_content_length(self):
        raw=b'<listing/>';body=io.BytesIO(raw);response=Mock(status=200)
        response.getheader.return_value=None;response.read1.side_effect=body.read
        connection=Mock();connection.getresponse.return_value=response
        path='/?'+urlencode({'list-type':'2','prefix':PREFIX,'max-keys':'1000'})
        with tempfile.TemporaryDirectory() as temp,SourceStore(temp) as store,patch('city_overture.PublicConnection',return_value=connection):
            self.assertEqual(store.get(path,1024,time.monotonic()+30),raw)

    def test_range_rejects_ignored_or_shifted_server_range(self):
        for status,content_range in [(200,None),(206,'bytes 1-4/100')]:
            with self.subTest(status=status),tempfile.TemporaryDirectory() as temp:
                response=Mock(status=status);response.getheader.side_effect=lambda key,default=None:{'Content-Range':content_range,'ETag':ETAG}.get(key,default)
                connection=Mock();connection.getresponse.return_value=response
                with SourceStore(temp) as store,patch('city_overture.PublicConnection',return_value=connection):
                    with self.assertRaises(ValueError):store.get('/'+KEY,4,time.monotonic()+30,(0,3,100),ETAG)
                    response.read1.assert_not_called()

    def test_remote_seek_reads_only_requested_extent(self):
        source=b'0123456789';store=Mock();store.get.side_effect=lambda path,limit,deadline,span,etag:source[span[0]:span[1]+1]
        remote=RangeFile(store,{'key':KEY,'bytes':10,'etag':ETAG})
        remote.seek(-3,2);self.assertEqual(remote.read(2),b'78');self.assertEqual(remote.read(),b'9')
        remote.seek(0);self.assertEqual(remote.read(0),b'')
        with self.assertRaises(ValueError):remote.seek(-1)

    def test_parquet_statistics_keep_only_intersecting_row_groups(self):
        rows=[{'bbox':{'xmin':0.,'ymin':0.,'xmax':1.,'ymax':1.}}, {'bbox':{'xmin':126.,'ymin':37.,'xmax':128.,'ymax':38.}}, {'bbox':{'xmin':130.,'ymin':40.,'xmax':131.,'ymax':41.}}]
        out=io.BytesIO();pq.write_table(pa.Table.from_pylist(rows),out,row_group_size=1)
        parquet=pq.ParquetFile(io.BytesIO(out.getvalue()))
        self.assertEqual(matching_groups(parquet.metadata,[126.7,37.4,127.2,37.8]),[1])
        out=io.BytesIO();pq.write_table(pa.table({'geometry':[b'test']}),out)
        with self.assertRaisesRegex(ValueError,'spatial-statistics'):matching_groups(pq.ParquetFile(io.BytesIO(out.getvalue())).metadata,[126,37,128,38])

if __name__=='__main__':unittest.main()
