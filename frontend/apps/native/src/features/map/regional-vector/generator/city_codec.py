"""City-v2 tile encoding and full pixel validation. Existing v1 stays unchanged."""
import io,zlib
from PIL import Image, ImageFile, features, __version__ as pillow_version

FORMATS={'image/jpeg':'JPEG','image/png':'PNG','image/webp':'WEBP'}
MAX_BYTES=8*1024*1024

def encoder_recipe(codec='webp',quality=90):
    if codec not in ('jpeg','webp','png') or type(quality)!=int or not 90<=quality<=96:
        raise ValueError('city-invalid-encoding')
    return {'codec':codec,'quality':quality if codec!='png' else None,
        'pillow':pillow_version,'library':features.version({'jpeg':'jpg','webp':'webp','png':'zlib'}[codec]),
        'subsampling':0 if codec=='jpeg' else None,'method':6 if codec=='webp' else None,
        'boundary':'lossless-png','storedSize':[512,512]}

def complete_png(raw):
    # Pillow may decode all IDAT pixels while accepting a missing IEND.
    # Validate every complete chunk and its CRC, then require terminal IEND.
    offset=8;first=True
    while offset+12<=len(raw):
        length=int.from_bytes(raw[offset:offset+4],'big');end=offset+12+length
        if end>len(raw):raise ValueError('city-png-incomplete')
        kind=raw[offset+4:offset+8]
        if first and (kind!=b'IHDR' or length!=13):raise ValueError('city-png-header')
        first=False
        if zlib.crc32(raw[offset+4:end-4])!=int.from_bytes(raw[end-4:end],'big'):raise ValueError('city-png-crc')
        if kind==b'IEND':
            if length or end!=len(raw):raise ValueError('city-png-terminal')
            return
        offset=end
    raise ValueError('city-png-incomplete')

def validate_tile(raw,mime):
    if mime not in FORMATS or not 0<len(raw)<=MAX_BYTES: raise ValueError('city-invalid-tile-mime-or-size')
    signatures={'image/jpeg':raw[:3]==b'\xff\xd8\xff',
        'image/png':raw[:8]==b'\x89PNG\r\n\x1a\n',
        'image/webp':raw[:4]==b'RIFF' and raw[8:12]==b'WEBP' and len(raw)>=12 and int.from_bytes(raw[4:8],'little')+8==len(raw)}
    if not signatures[mime]: raise ValueError('city-tile-signature')
    if mime=='image/png':complete_png(raw)
    if ImageFile.LOAD_TRUNCATED_IMAGES: raise ValueError('city-permissive-decoder-disabled')
    try:
        with Image.open(io.BytesIO(raw)) as image:
            if image.format!=FORMATS[mime] or image.size!=(512,512) or getattr(image,'n_frames',1)!=1:
                raise ValueError('city-tile-format-dimensions-or-animation')
            image.load() # Header dimensions alone are not sufficient.
            rgba=image.convert('RGBA')
            if mime!='image/png' and rgba.getchannel('A').getextrema()!=(255,255):
                raise ValueError('city-tile-nonopaque')
            return rgba
    except (OSError,SyntaxError) as error:
        raise ValueError('city-tile-decode') from error

def encode_city_v2(page,codec='webp',quality=90):
    recipe=encoder_recipe(codec,quality)
    if page.size!=(512,512): raise ValueError('city-tile-dimensions')
    page=page.convert('RGBA');out=io.BytesIO()
    if page.getchannel('A').getextrema()!=(255,255) or codec=='png':
        page.save(out,'PNG',optimize=True);mime='image/png'
    elif codec=='webp':
        page.convert('RGB').save(out,'WEBP',quality=quality,method=6);mime='image/webp'
    else:
        previous=ImageFile.MAXBLOCK
        try:
            ImageFile.MAXBLOCK=max(previous,512*512*4)
            page.convert('RGB').save(out,'JPEG',quality=quality,subsampling=0,optimize=True);mime='image/jpeg'
        finally:ImageFile.MAXBLOCK=previous
    raw=out.getvalue()
    validate_tile(raw,mime)
    return raw,mime
