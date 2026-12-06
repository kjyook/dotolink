"""Deterministic local-only resource fixtures; generated outside measured cgroups."""
import hashlib
import io
import json
import struct
import zlib
import re
import importlib.metadata
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path('/fixtures')
LIMIT = 8 * 1024 * 1024

# The image supplies exactly the pinned installed runtime and model bytes. This check
# runs without network; the fixture generator never installs or downloads anything.
import yaml
lock = json.loads(Path('/bundle/models.lock.json').read_text())
for model, definition in lock.items():
    for name, expected in definition['files'].items():
        data = (Path('/app/ocr/models') / model / name).read_bytes()
        assert len(data) == expected['bytes'] and hashlib.sha256(data).hexdigest() == expected['sha256']
characters = yaml.safe_load(Path('/app/ocr/models/recognizer/inference.yml').read_bytes())['PostProcess']['character_dict']
assert Path('/app/ocr/models/recognizer/keys.txt').read_text() == '\n'.join(characters) + '\n'
for name, version in re.findall(r'^([A-Za-z0-9_-]+)==([^\s]+)', Path('/bundle/requirements.lock').read_text(), re.M):
    assert importlib.metadata.version(name) == version, name

def sized(data, kind):
    if kind == 'JPEG':
        # Legal APP15 segments before EOI; exercise the byte and pixel ceilings together.
        padding = LIMIT - len(data)
        chunks = []
        while padding:
            size = min(65537, padding)
            if 0 < padding - size < 4:
                size -= 4
            assert size >= 4
            chunks.append(b'\xff\xef' + struct.pack('>H', size - 2) + b'\0' * (size - 4))
            padding -= size
        return data[:-2] + b''.join(chunks) + data[-2:]
    if kind == 'PNG':
        value = b'ppAD' + b'\0' * (LIMIT - len(data) - 12)
        chunk = struct.pack('>I', len(value) - 4) + value + struct.pack('>I', zlib.crc32(value))
        return data[:-12] + chunk + data[-12:]
    padding = LIMIT - len(data) - 8
    assert padding >= 0 and padding % 2 == 0
    return b'RIFF' + struct.pack('<I', LIMIT - 8) + data[8:] + b'JUNK' + struct.pack('<I', padding) + b'\0' * padding

ROOT.mkdir(exist_ok=True)
image = Image.new('RGB', (5000, 5000), '#ece8df')
draw = ImageDraw.Draw(image)
for y in range(0, 5000, 100):
    draw.rectangle((0, y, 4999, y + 40), fill=(y % 251, 90, 120))
for kind, extension in [('JPEG', 'jpg'), ('PNG', 'png'), ('WEBP', 'webp')]:
    output = io.BytesIO()
    image.save(output, format=kind)
    data = sized(output.getvalue(), kind)
    assert len(data) == LIMIT
    with Image.open(io.BytesIO(data)) as check:
        assert check.size == (5000, 5000)
        check.load()
    (ROOT / ('codec.' + extension)).write_bytes(data)
image.close()
blank = Image.new('RGB', (8000, 4000), 'white')
blank.save(ROOT / 'ocr-blank.jpg')
dense = blank.copy()
draw = ImageDraw.Draw(dense)
font = ImageFont.load_default(size=70)
for y in range(100, 3900, 150):
    for x in (100, 2700, 5300):
        draw.text((x, y), 'PINPOP CAFE 1234', font=font, fill='black')
# One actual long line exercises recognition's bounded aspect-ratio resize.
draw.text((60, 3950), 'PINPOP1234567890' * 16, font=ImageFont.load_default(size=28), fill='black')
dense.save(ROOT / 'ocr-dense.jpg', quality=90)
blank.close()
dense.close()
small = Image.new('RGB', (640, 480), '#1264a0')
small.save(ROOT / 'small.png')
small.close()
files = {p.name: {'bytes': p.stat().st_size, 'sha256': hashlib.sha256(p.read_bytes()).hexdigest()}
         for p in sorted(ROOT.iterdir()) if p.is_file()}
(ROOT / 'fixtures.json').write_text(json.dumps(files, sort_keys=True, indent=2) + '\n')
print(json.dumps(files, sort_keys=True))
