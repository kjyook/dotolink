"""Normalize and encode complete generated portraits, without recoloring or assembly.

Usage: python prepare-delivery.py REPOSITORY_ROOT
Requires the pinned Pillow/libwebp encoder from the approved delivery spec.
All source PNGs and prompts are durable under delivery/my-home-v2-r1/authoring.
"""
import hashlib
import json
import sys
from pathlib import Path

import PIL
from PIL import Image, ImageDraw, features

REPO = Path(sys.argv[1]).resolve()
ROOT = REPO / 'frontend/apps/native/assets/my-home/delivery/my-home-v2-r1'
BODIES = ['acorn', 'chestnut', 'milk-cream', 'black-sesame', 'cookie-patches',
          'honey-butter', 'strawberry-milk', 'mint-choco', 'blueberry',
          'matcha-forest', 'autumn-maple', 'starry-night']
OUTFITS = ['clover-frog', 'forest-mushroom', 'butter-chick']
assert PIL.__version__ == '12.3.0' and features.version('webp') == '1.6.0'
inputs = json.loads((ROOT / 'authoring/sources/index.json').read_text())
assert len(inputs) == 36
by_pair = {(item['body'], item['outfit']): item for item in inputs}
assert set(by_pair) == {(body, outfit) for body in BODIES for outfit in OUTFITS}
for directory in ['authoring/masters', 'authoring/review', 'images/runtime', 'images/thumbnails']:
    (ROOT / directory).mkdir(parents=True, exist_ok=True)


def digest(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def details(path):
    image = Image.open(path).convert('RGBA')
    return {'file': str(path.relative_to(ROOT)), 'sha256': digest(path),
            'bytes': path.stat().st_size, 'width': image.width, 'height': image.height,
            'alphaRange': list(image.getchannel('A').getextrema()),
            'alphaSha256': hashlib.sha256(image.getchannel('A').tobytes()).hexdigest()}


def webp(image, path, avatar=False):
    if avatar:
        image.save(path, format='WEBP', quality=95, method=6, alpha_quality=100)
    else:
        image.save(path, format='WEBP', lossless=True, method=6)
    decoded = Image.open(path).convert('RGBA')
    assert decoded.size == image.size
    assert decoded.getchannel('A').tobytes() == image.getchannel('A').tobytes()
    return details(path)


records = []
for outfit in OUTFITS:
    sheet = Image.new('RGB', (4 * 256, 3 * 280), '#f3efe8')
    draw = ImageDraw.Draw(sheet)
    for index, body in enumerate(BODIES):
        item = by_pair[(body, outfit)]
        filename = f'avatar.{body}.{outfit}.png'
        assert item['file'] == f'authoring/sources/{filename}'
        source = ROOT / item['file']
        assert digest(source) == item['sha256']
        image = Image.open(source).convert('RGBA')
        assert image.getchannel('A').getextrema() == (0, 255)
        # Whole-portrait fit only. Preserve anatomy/clothing and never crop internally.
        # Match prepare-complete-masters.py: imperceptible generated alpha specks
        # must not move the whole portrait or change its fit across body colors.
        bbox = image.getchannel('A').point(lambda alpha: 255 if alpha > 128 else 0).getbbox()
        assert bbox is not None
        image = image.crop(bbox)
        scale = min(900 / image.width, 900 / image.height)
        image = image.resize((round(image.width * scale), round(image.height * scale)), Image.Resampling.LANCZOS)
        canvas = Image.new('RGBA', (1024, 1024))
        canvas.alpha_composite(image, ((1024 - image.width) // 2, 968 - image.height))
        master = ROOT / 'authoring/masters' / filename
        canvas.save(master)
        encoded = []
        for density in [1, 2]:
            frame = canvas if density == 2 else canvas.resize((512, 512), Image.Resampling.LANCZOS)
            target = ROOT / 'images/runtime' / filename.replace('.png', '@2x.webp' if density == 2 else '.webp')
            encoded.append({'scale': density, **webp(frame, target, True)})
        tile = canvas.resize((256, 256), Image.Resampling.LANCZOS)
        sheet.paste(tile, ((index % 4) * 256, (index // 4) * 280), tile)
        draw.text(((index % 4) * 256 + 8, (index // 4) * 280 + 258), body, fill='#342a38')
        if body == 'acorn':
            thumbnail = canvas.copy()
            thumbnail.thumbnail((116, 116), Image.Resampling.LANCZOS)
            square = Image.new('RGBA', (128, 128))
            square.alpha_composite(thumbnail, ((128 - thumbnail.width) // 2, (128 - thumbnail.height) // 2))
            webp(square, ROOT / f'images/thumbnails/outfit.{outfit}.webp')
        records.append({'body': body, 'outfit': outfit, 'source': details(source),
                        'master': details(master), 'runtime': encoded})
    sheet.save(ROOT / f'authoring/review/{outfit}.jpg', quality=95)

overview = Image.new('RGB', (1536, 3 * 280), '#f3efe8')
draw = ImageDraw.Draw(overview)
for index, record in enumerate(records):
    row, column = divmod(index, 12)
    tile = Image.open(ROOT / record['master']['file']).convert('RGBA').resize((128, 128), Image.Resampling.LANCZOS)
    overview.paste(tile, (column * 128, row * 280 + 40), tile)
    draw.text((column * 128 + 2, row * 280 + 174), record['body'], fill='#342a38')
    draw.text((column * 128 + 2, row * 280 + 192), record['outfit'], fill='#342a38')
overview.save(ROOT / 'authoring/review/36-costumes.jpg', quality=95)
provenance = {
    'status': 'prepared-immutable-artwork',
    'runtimeReadinessAuthority': 'Approved Work verification and source-free closure; this metadata is artwork preparation only.',
    'designReference': {'fileKey': 'public-design', 'pageId': '5031:2', 'collectionId': '5033:74'},
    'sourceApproval': 'Selected frog, mushroom and chick concepts; delivery spec approved by Diwoni, 2026-10-23.',
    'generation': 'Built-in image_gen, one complete transparent portrait per color; prompts and input hashes in authoring/sources/index.json.',
    'normalization': 'Whole alpha>128 bounding box, matching prepare-complete-masters.py; uniform fit to 900px within 1024px canvas; centered x and bottom 968. No recoloring, anatomical edits or component assembly.',
    'encoder': {'pillow': PIL.__version__, 'libwebp': features.version('webp'),
                'avatar': {'quality': 95, 'method': 6, 'alpha_quality': 100},
                'thumbnail': {'lossless': True, 'method': 6}},
    'portraits': records,
    'thumbnails': [details(ROOT / f'images/thumbnails/outfit.{outfit}.webp') for outfit in OUTFITS],
    'visualReview': 'Static source/sheet inspection is recorded in authoring/review/inspection.json. Actual OS/GPU/fitting diagnostics are optional under Approved reapproval #1928; automated file and composition checks remain mandatory.'
}
(ROOT / 'provenance.json').write_text(json.dumps(provenance, ensure_ascii=False, indent=2) + '\n')
print(json.dumps({'portraits': len(records), 'runtimeImages': 72, 'thumbnails': 3,
                  'pillow': PIL.__version__, 'libwebp': features.version('webp')}))
