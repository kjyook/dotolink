"""Pinned public building supplements; archived bounded HTTP ranges, no credentials.

Only the approved 2026-09-23.1 building release is read. Parquet metadata selects
row groups before reading geography. All received source bytes remain recoverable.
"""
from pathlib import Path
from datetime import datetime,timezone
from urllib.parse import urlencode,parse_qs
from email.utils import parsedate_to_datetime
import argparse,fcntl,hashlib,io,json,math,os,re,shutil,socket,ssl,time
import xml.etree.ElementTree as ET
import certifi
from city_fetch import PublicConnection
from city_sources import MAX_FILE,MAX_INPUT,RESERVE,sha_file

HOST='overturemaps-us-west-2.s3.us-west-2.amazonaws.com'
PREFIX='release/2026-09-23.1/theme=buildings/type=building/'
NS={'s':'http://s3.amazonaws.com/doc/2006-03-01/'}
MAX_LISTING=1024**2

def valid_key(key):
    if not isinstance(key,str) or not key.startswith(PREFIX) or not re.fullmatch(r'part-[A-Za-z0-9_.-]+\.parquet',key[len(PREFIX):]):
        raise ValueError('overture-release-path')
    return key

def parse_listing(raw):
    if len(raw)>MAX_LISTING or b'<!' in raw:raise ValueError('overture-listing-xml')
    root=ET.fromstring(raw)
    if root.tag!='{'+NS['s']+'}ListBucketResult' or root.findtext('s:Name',namespaces=NS)!='overturemaps-us-west-2':raise ValueError('overture-listing-bucket')
    if root.findtext('s:Prefix',namespaces=NS)!=PREFIX:raise ValueError('overture-listing-prefix')
    files=[]
    for node in root.findall('s:Contents',NS):
        key=valid_key(node.findtext('s:Key',namespaces=NS));size=int(node.findtext('s:Size',namespaces=NS));etag=node.findtext('s:ETag',namespaces=NS)
        if not 8<size<=MAX_FILE or not re.fullmatch(r'"[a-f0-9-]+"',etag or ''):raise ValueError('overture-object-identity')
        files.append({'key':key,'bytes':size,'etag':etag})
    if root.findtext('s:IsTruncated',namespaces=NS) not in ('true','false') or len(files)>1000:raise ValueError('overture-listing-pagination')
    token=root.findtext('s:NextContinuationToken',namespaces=NS)
    if root.findtext('s:IsTruncated',namespaces=NS)=='true' and not token:raise ValueError('overture-listing-pagination')
    if token is not None and (len(token)>4096 or not re.fullmatch(r'[A-Za-z0-9+/=]+',token)):raise ValueError('overture-listing-token')
    return files,token

class SourceStore:
    def __init__(self,source_root):
        self.source_root=Path(source_root).resolve();self.root=self.source_root/'overture-2026-09-23.1';self.root.mkdir(exist_ok=True)
        self.used=0
        for p in self.source_root.rglob('*'):
            if p.is_symlink():raise ValueError('overture-source-symlink')
            if p.is_file():self.used+=p.stat().st_size
        self.held=None
    def __enter__(self):
        self.held=os.fdopen(os.open(self.root/'.acquisition.lock',os.O_CREAT|os.O_RDWR|os.O_NOFOLLOW,0o600),'a')
        fcntl.flock(self.held,fcntl.LOCK_EX|fcntl.LOCK_NB);return self
    def __exit__(self,*args):self.held.close()
    def get(self,path,limit,deadline,byte_range=None,etag=None):
        if byte_range is None:
            query=parse_qs(path[2:],strict_parsing=True) if path.startswith('/?') else {}
            if set(query) not in ({'list-type','prefix','max-keys'},{'list-type','prefix','max-keys','continuation-token'}) or any(query.get(k)!=[v] for k,v in [('list-type','2'),('prefix',PREFIX),('max-keys','1000')]):raise ValueError('overture-listing-path')
            if 'continuation-token' in query and (len(query['continuation-token'])!=1 or not re.fullmatch(r'[A-Za-z0-9+/=]{1,4096}',query['continuation-token'][0])):raise ValueError('overture-listing-token')
        else:
            valid_key(path[1:]);start,end,total=byte_range
            if not 0<=start<=end<total<=MAX_FILE or end-start+1!=limit:raise ValueError('overture-range')
        identity={'host':HOST,'path':path,'range':byte_range,'etag':etag}
        name=hashlib.sha256(json.dumps(identity,sort_keys=True).encode()).hexdigest();folder=self.root/'ranges';folder.mkdir(exist_ok=True)
        dest=folder/(name+'.bin');receipt=folder/(name+'.json')
        if dest.exists() or receipt.exists():
            if dest.is_symlink() or receipt.is_symlink() or not dest.is_file() or not receipt.is_file():raise ValueError('overture-source-partial')
            saved=json.loads(receipt.read_bytes())
            if saved.get('identity')!=json.loads(json.dumps(identity)) or saved['bytes']!=dest.stat().st_size or saved['sha256']!=sha_file(dest):raise ValueError('overture-source-changed')
            return dest.read_bytes()
        if self.used+limit>MAX_INPUT or shutil.disk_usage(self.root).free<RESERVE+limit*2:raise ValueError('overture-source-budget')
        partial=dest.with_suffix('.partial')
        if partial.exists() or partial.is_symlink():raise ValueError('overture-source-partial')
        for attempt in range(2):
            if self.used+limit>MAX_INPUT:raise ValueError('overture-source-budget')
            connection=PublicConnection(ssl.create_default_context(cafile=certifi.where()),deadline,host=HOST);response=None;retry=1
            try:
                headers={'Accept-Encoding':'identity','User-Agent':'PinPop-offline-cartography/1'}
                if byte_range:headers.update({'Range':f'bytes={start}-{end}','If-Match':etag})
                connection.request('GET',path,headers=headers);connection.set_read_timeout();response=connection.getresponse()
                if response.status==429:
                    value=response.getheader('Retry-After')
                    if not value:raise ValueError('overture-rate-limited')
                    retry=float(value) if value.isdigit() else max(0,parsedate_to_datetime(value).timestamp()-time.time())
                    raise TimeoutError('overture-rate-limited')
                if 500<=response.status<600:raise TimeoutError('overture-provider-unavailable')
                if response.status!=(206 if byte_range else 200):raise ValueError('overture-http-'+str(response.status))
                if response.getheader('Content-Encoding') not in (None,'identity'):raise ValueError('overture-content-encoding')
                if byte_range and (response.getheader('Content-Range')!=f'bytes {start}-{end}/{total}' or response.getheader('ETag')!=etag):raise ValueError('overture-range-identity')
                declared=response.getheader('Content-Length')
                size=int(declared) if declared is not None else None
                if size is not None and not 0<size<=limit or byte_range and size!=limit:raise ValueError('overture-response-size')
                received=0
                with partial.open('xb') as out:
                    while True:
                        connection.set_read_timeout();chunk=response.read1(min(1024**2,(size if size is not None else limit)-received+1))
                        if not chunk:break
                        received+=len(chunk)
                        if received>(size if size is not None else limit):raise ValueError('overture-response-size')
                        out.write(chunk)
                if not received or size is not None and received!=size:raise ValueError('overture-incomplete-body')
                size=received
                partial.rename(dest)
                record={'identity':identity,'bytes':size,'sha256':sha_file(dest),'acquiredAt':datetime.now(timezone.utc).isoformat()}
                receipt.write_text(json.dumps(record,sort_keys=True)+'\n');self.used+=size+receipt.stat().st_size
                return dest.read_bytes()
            except (TimeoutError,socket.timeout):
                # Keep interrupted received bytes as evidence, never as a cache hit.
                if partial.exists():
                    self.used+=partial.stat().st_size;partial.rename(folder/(name+f'.attempt-{attempt}.interrupted'))
                if attempt or time.monotonic()+retry>=deadline:raise
                time.sleep(retry)
            finally:
                if response:response.close()
                connection.close()
        raise ValueError('overture-incomplete')
    def listing(self):
        token=None;seen=set();files=[]
        for page in range(64):
            query={'list-type':'2','prefix':PREFIX,'max-keys':'1000'}
            if token:query['continuation-token']=token
            rows,token=parse_listing(self.get('/?'+urlencode(query),MAX_LISTING,time.monotonic()+1800))
            for row in rows:
                if row['key'] in seen:raise ValueError('overture-listing-duplicate')
                seen.add(row['key']);files.append(row)
            if token is None:return sorted(files,key=lambda f:f['key'])
        raise ValueError('overture-listing-limit')

class RangeFile(io.RawIOBase):
    def __init__(self,store,entry):
        self.store=store;self.entry=entry;self.position=0;self.deadline=time.monotonic()+1800
    def readable(self):return True
    def seekable(self):return True
    def tell(self):return self.position
    def seek(self,offset,whence=0):
        value=offset+(self.position if whence==1 else self.entry['bytes'] if whence==2 else 0)
        if whence not in (0,1,2) or not 0<=value<=self.entry['bytes']:raise ValueError('overture-seek')
        self.position=value;return value
    def read(self,size=-1):
        end=self.entry['bytes'] if size<0 else min(self.entry['bytes'],self.position+size)
        if end<=self.position:return b''
        raw=self.store.get('/'+self.entry['key'],end-self.position,self.deadline,(self.position,end-1,self.entry['bytes']),self.entry['etag'])
        self.position=end;return raw

def matching_groups(metadata,bounds):
    a,b,c,d=bounds;result=[]
    for n in range(metadata.num_row_groups):
        group=metadata.row_group(n);stats={group.column(i).path_in_schema:group.column(i).statistics for i in range(group.num_columns)}
        values=[]
        for field,method in [('xmin','min'),('ymin','min'),('xmax','max'),('ymax','max')]:
            stat=stats.get('bbox.'+field)
            if stat is None or not stat.has_min_max:raise ValueError('overture-missing-spatial-statistics')
            values.append(getattr(stat,method))
        x0,y0,x1,y1=values
        if not all(isinstance(v,(int,float)) and math.isfinite(v) for v in values) or not -180<=x0<=x1<=180 or not -90<=y0<=y1<=90:raise ValueError('overture-invalid-spatial-statistics')
        if x0<=c and x1>=a and y0<=d and y1>=b:result.append(n)
    return result

def acquire_buildings(source_root,bounds):
    import pyarrow.compute as pc
    import pyarrow.parquet as pq
    a,b,c,d=bounds
    with SourceStore(source_root) as store:
        files=store.listing();selected=[];target=store.root/'seoul-selected';target.mkdir(exist_ok=True)
        print(json.dumps({'parquetFiles':len(files),'bounds':bounds}),flush=True)
        for number,entry in enumerate(files):
            remote=RangeFile(store,entry);parquet=pq.ParquetFile(remote,pre_buffer=False)
            groups=matching_groups(parquet.metadata,bounds)
            if groups:
                table=parquet.read_row_groups(groups,columns=['id','geometry','bbox','sources'],use_threads=False)
                coords=table['bbox'].combine_chunks()
                keep=pc.and_(pc.and_(pc.less_equal(coords.field('xmin'),c),pc.greater_equal(coords.field('xmax'),a)),pc.and_(pc.less_equal(coords.field('ymin'),d),pc.greater_equal(coords.field('ymax'),b)))
                table=table.filter(keep)
                if table.num_rows:
                    if store.used+table.nbytes*2>MAX_INPUT or shutil.disk_usage(target).free<RESERVE+table.nbytes*2:raise ValueError('overture-source-budget')
                    filename=Path(entry['key']).name;dest=target/filename
                    temporary=dest.with_suffix('.next');pq.write_table(table,temporary,compression='zstd')
                    if dest.exists():
                        if sha_file(dest)!=sha_file(temporary):raise ValueError('overture-derived-source-changed')
                        temporary.unlink()
                    else:temporary.rename(dest);store.used+=dest.stat().st_size
                    selected.append({'source':entry,'rowGroups':groups,'file':str(dest.relative_to(store.root)),'sha256':sha_file(dest),'features':table.num_rows})
            parquet.close();remote.close()
            if number%25==0 or groups:print(json.dumps({'filesScanned':number+1,'total':len(files),'selectedFiles':len(selected),'archivedBytes':store.used}),flush=True)
        result={'release':'2026-09-23.1','bounds':bounds,'filesScanned':len(files),'selected':selected,'features':sum(f['features'] for f in selected),'license':'Preserve per-feature sources and Overture/OSM/provider attribution.'}
        (target/'manifest.json').write_text(json.dumps(result,indent=2)+'\n');return result

if __name__=='__main__':
    p=argparse.ArgumentParser();p.add_argument('source_root');p.add_argument('--bounds',nargs=4,type=float,required=True)
    args=p.parse_args();print(json.dumps(acquire_buildings(args.source_root,args.bounds)))
