"""Pinned public OSM input for offline painted-map authoring (never app runtime)."""
from pathlib import Path
from datetime import datetime, timezone
import argparse, fcntl, hashlib, json, os, shutil, socket, ssl, time
import certifi
from city_fetch import PublicConnection

SOURCE_URL = 'https://download.geofabrik.de/asia/south-korea-261016.osm.pbf'
SOURCE_NAME = 'south-korea-261016.osm.pbf'
SOURCE_BYTES = 289438576
SOURCE_SHA256 = '5844138cdd171124886805c0c943bdab9bc009b8102478e9b6e720bafa82f87f'
MAX_FILE = 1024**3
MAX_INPUT = 16 * 1024**3
RESERVE = 20 * 1024**3

def sha_file(path):
    h = hashlib.sha256()
    with Path(path).open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024**2), b''): h.update(chunk)
    return h.hexdigest()

def verified_archive(directory):
    """Verify a restored archive against the approved fixed source, not its receipt."""
    root = Path(directory)
    destination, record = root / SOURCE_NAME, root / (SOURCE_NAME + '.json')
    if destination.is_symlink() or record.is_symlink(): raise ValueError('source-symlink')
    saved = json.loads(record.read_bytes())
    if (saved['url'] != SOURCE_URL or saved['sha256'] != SOURCE_SHA256
            or saved['bytes'] != SOURCE_BYTES or destination.stat().st_size != SOURCE_BYTES
            or sha_file(destination) != SOURCE_SHA256):
        raise ValueError('source-checkpoint-mismatch')
    return saved


def acquire(directory):
    root = Path(directory)
    root.mkdir(parents=True, exist_ok=True)
    if root.is_symlink(): raise ValueError('source-symlink')
    descriptor = os.open(root / '.acquisition.lock', os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    with os.fdopen(descriptor, 'a') as lock:
        try: fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        except BlockingIOError as error: raise ValueError('source-acquisition-busy') from error
        return _acquire_locked(root.resolve())


def _acquire_locked(root):
    destination, record = root / SOURCE_NAME, root / (SOURCE_NAME + '.json')
    if destination.is_symlink() or record.is_symlink(): raise ValueError('source-symlink')
    if destination.exists() or record.exists():
        return verified_archive(root)
    total = 0
    for p in root.rglob('*'):
        if p.is_symlink(): raise ValueError('source-symlink')
        if p.is_file(): total += p.stat().st_size
    if total + MAX_FILE > MAX_INPUT: raise ValueError('source-total-budget')
    if shutil.disk_usage(root).free < RESERVE + MAX_FILE: raise ValueError('source-disk-reserve')
    partial = root / (SOURCE_NAME + '.partial')
    if partial.exists() or partial.is_symlink(): raise ValueError('source-incomplete-remove-owned-partial-first')
    deadline = time.monotonic() + 1800
    for attempt in range(2):
        connection = PublicConnection(ssl.create_default_context(cafile=certifi.where()), deadline)
        retry_delay = 1
        response = None
        owns_partial = False
        try:
            connection.request('GET', '/asia/' + SOURCE_NAME,
                headers={'Accept-Encoding':'identity', 'User-Agent':'PinPop-offline-cartography/1'})
            connection.set_read_timeout()
            response = connection.getresponse()
            if response.status == 429:
                from email.utils import parsedate_to_datetime
                value = response.getheader('Retry-After')
                if not value: raise ValueError('source-rate-limited')
                retry_delay = float(value) if value.isdigit() else max(0, parsedate_to_datetime(value).timestamp()-time.time())
                raise TimeoutError('source-rate-limited')
            if 500 <= response.status < 600: raise TimeoutError('source-provider-unavailable')
            if response.status != 200: raise ValueError('source-http-' + str(response.status))
            if response.getheader('Content-Encoding') not in (None, 'identity'):
                raise ValueError('source-content-encoding')
            expected = int(response.getheader('Content-Length', '0'))
            if expected != SOURCE_BYTES or expected > MAX_FILE: raise ValueError('source-file-budget')
            size, h = 0, hashlib.sha256()
            # read1 permits a deadline check between socket reads; do not follow redirects.
            with partial.open('xb') as stream:
                owns_partial = True
                while True:
                    remaining = deadline - time.monotonic()
                    if remaining <= 0: raise ValueError('source-total-timeout')
                    connection.set_read_timeout()
                    chunk = response.read1(1024**2)
                    if not chunk: break
                    size += len(chunk)
                    if size > expected or size > MAX_FILE: raise ValueError('source-file-budget')
                    stream.write(chunk); h.update(chunk)
            if size != expected: raise ValueError('source-incomplete-body')
            if h.hexdigest() != SOURCE_SHA256: raise ValueError('source-snapshot-mismatch')
            saved = dict(url=SOURCE_URL, acquiredAt=datetime.now(timezone.utc).isoformat(),
                file=SOURCE_NAME, bytes=size, sha256=h.hexdigest(),
                license='ODbL-1.0', attribution='© OpenStreetMap contributors',
                source='Geofabrik South Korea dated extract', lastModified=response.getheader('Last-Modified'))
            partial.rename(destination)
            record.write_text(json.dumps(saved, indent=2, ensure_ascii=False)+'\n')
            return saved
        except (TimeoutError, socket.timeout):
            if owns_partial and partial.exists(): partial.unlink()
            if attempt or time.monotonic()+retry_delay >= deadline: raise
            time.sleep(retry_delay)
        except BaseException:
            if owns_partial and partial.exists(): partial.unlink()
            raise
        finally:
            if response is not None: response.close()
            connection.close()
    raise ValueError('source-incomplete')

if __name__ == '__main__':
    parser = argparse.ArgumentParser(); parser.add_argument('directory')
    print(json.dumps(acquire(parser.parse_args().directory), ensure_ascii=False))
