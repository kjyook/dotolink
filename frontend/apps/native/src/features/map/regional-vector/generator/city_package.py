"""Space-sharded delivery ZIPs; archive inputs remain outside app and Git."""
from pathlib import Path
import argparse,json,shutil,zipfile,stat
from city_batch import RESERVE
from city_inventory import verify_package,read_regular,strict_json,ROOT_LIMIT,SHARD_LIMIT,MAX_BYTES,PROFILES
from painted_regions import encode,digest
from city_sources import sha_file

DEPLOYMENT="""# 도토리 지도 타일 배포

1. root ZIP과 모든 shard ZIP의 SHA256을 packages.json과 대조하고 같은 빈 디렉터리에 풀어주세요.
2. 앱 저장소와 같은 source ref의 publish-map을 사용합니다. 원본 source archive는 별도 보존합니다.
3. immutable region/revision 객체를 먼저 게시하고 전수 read-back 후 release.json만 CAS로 교체합니다.
4. 타일 MIME은 inventory 값(JPEG/WebP/PNG)을 사용합니다. 파일 확장자로 추정하지 않습니다.
5. immutable 객체는 public, max-age=31536000, immutable; release.json은 no-store입니다. 없는 타일은 true 404입니다.
6. 실패 시 이전 stable pointer를 지역별 CAS로 복구합니다. 다른 도시와 Web/API 경로는 변경하지 않습니다.

이 ZIP은 게시 완료를 뜻하지 않습니다. 실제 CDN 게시에는 승인된 execution record가 필요합니다.
"""

def delivery_budget(inventory):
    # STORED tiles + each actual shard JSON + bounded local/central ZIP64
    # headers. Validated XYZ keys are short; 512 bytes/member also covers
    # UTF-8 names, extra fields and end records. Eight bounded metadata files
    # cover root/proof/recipe/mask and both delivery indexes without relying
    # on compression savings. This is additional space, not final output size.
    return (inventory['encodedBytes'] + sum(s['bytes'] for s in inventory['shards'])
        + (inventory['entryCount'] + len(inventory['shards']) + 8)*512
        + ROOT_LIMIT*8)

def package_city(root,destination,profiles=PROFILES):
    root=Path(root);destination=Path(destination)
    if destination.resolve()==root.resolve() or destination.resolve().is_relative_to(root.resolve()):raise ValueError('city-package-inside-export')
    verified=verify_package(root,profiles)
    inventory=strict_json(read_regular(root,'inventory.json',ROOT_LIMIT))
    destination.mkdir(parents=True,exist_ok=True)
    if shutil.disk_usage(destination).free<RESERVE+delivery_budget(inventory):raise ValueError('city-package-storage-reserve')
    packages=[]
    for index,shard in enumerate(inventory['shards']):
        shard_raw=read_regular(root,shard['path'],SHARD_LIMIT)
        if digest(shard_raw)!=shard['sha256']:raise ValueError('city-package-shard-drift')
        entries=strict_json(shard_raw)
        name=f"{inventory['region']}-{index:06d}.zip";path=destination/name
        expected={shard['path']:(len(shard_raw),digest(shard_raw))}
        with zipfile.ZipFile(path,'w',compression=zipfile.ZIP_STORED,allowZip64=True) as archive:
            archive.writestr(shard['path'],shard_raw)
            for entry in entries:
                raw=read_regular(root,entry['key'],16384 if entry['contentType']=='application/json' else MAX_BYTES)
                if len(raw)!=entry['encodedBytes'] or digest(raw)!=entry['sha256']:raise ValueError('city-package-input-drift')
                archive.writestr(entry['key'],raw);expected[entry['key']]=(len(raw),digest(raw))
        verify_zip(path,expected)
        packages.append(dict(file=name,sha256=sha_file(path),bytes=path.stat().st_size,shard=shard['path'],entryCount=len(entries)))
    package_index=dict(schemaVersion=1,region=inventory['region'],revision=inventory['revision'],inventorySha256=verified['inventorySha256'],packages=packages)
    package_raw=encode(package_index);(destination/'packages.json').write_bytes(package_raw)
    metadata=['inventory.json','release.json','municipal-mask.geojson','recipe.json']
    pinned={'inventory.json':verified['inventorySha256'],'release.json':inventory['releaseSha256'],
        'municipal-mask.geojson':inventory['maskSha256'],'recipe.json':inventory['recipeSha256']}
    recipe=strict_json(read_regular(root,'recipe.json',ROOT_LIMIT))
    if recipe.get('encodingProofSha256'):pinned['encoding-proof.json']=recipe['encodingProofSha256']
    if (root/'encoding-proof.json').exists():metadata.append('encoding-proof.json')
    name=f"{inventory['region']}-root.zip";path=destination/name;expected={}
    with zipfile.ZipFile(path,'w',compression=zipfile.ZIP_DEFLATED,allowZip64=True) as archive:
        for key in metadata:
            raw=read_regular(root,key,ROOT_LIMIT)
            if digest(raw)!=pinned.get(key):raise ValueError('city-package-metadata-drift')
            archive.writestr(key,raw);expected[key]=(len(raw),digest(raw))
        for key,raw in [('packages.json',package_raw),('DEPLOYMENT.md',DEPLOYMENT.encode())]:
            archive.writestr(key,raw);expected[key]=(len(raw),digest(raw))
    verify_zip(path,expected)
    # Root payload identity is checked after packaging too; no mixed revision ZIP.
    if digest(read_regular(root,'inventory.json',ROOT_LIMIT))!=verified['inventorySha256']:raise ValueError('city-package-root-drift')
    receipt=dict(**verified,rootZip=dict(file=name,sha256=sha_file(path),bytes=path.stat().st_size),packages=packages)
    (destination/'delivery.json').write_bytes(encode(receipt))
    return receipt

def verify_zip(path,expected):
    with zipfile.ZipFile(path) as archive:
        members=archive.infolist()
        if len(members)!=len(expected) or len({e.filename for e in members})!=len(members) or set(archive.namelist())!=set(expected):raise ValueError('city-zip-member-set')
        for member in members:
            if member.is_dir() or stat.S_ISLNK(member.external_attr>>16):raise ValueError('city-zip-member-type')
            size,sha=expected[member.filename]
            if member.file_size!=size:raise ValueError('city-zip-member-size')
            with archive.open(member) as stream:
                import hashlib
                h=hashlib.sha256();count=0
                for chunk in iter(lambda:stream.read(1024*1024),b''):h.update(chunk);count+=len(chunk)
            if count!=size or h.hexdigest()!=sha:raise ValueError('city-zip-member-digest')

if __name__=='__main__':
    parser=argparse.ArgumentParser();parser.add_argument('export_directory');parser.add_argument('destination');args=parser.parse_args()
    print(json.dumps(package_city(args.export_directory,args.destination)))
