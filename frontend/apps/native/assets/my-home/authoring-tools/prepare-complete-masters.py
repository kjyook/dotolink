"""Normalize whole Figma portraits; never separate body parts or clothing.

Usage: python prepare-complete-masters.py INPUT_DIR ASSET_ROOT
The source inventory pins the full raw input, not an old layered candidate.
"""
from pathlib import Path
import sys,json,hashlib
from PIL import Image
inputs=Path(sys.argv[1]).resolve();assets=Path(sys.argv[2]).resolve()
root=assets/'authoring/complete-masters'
entries=json.loads((root/'index.json').read_text())
for entry in entries:
 p=inputs/entry['localInput']
 assert hashlib.sha256(p.read_bytes()).hexdigest()==entry['actualInputSha256'],p
 im=Image.open(p).convert('RGBA')
 if entry['name']!='none':im=im.crop((im.width//2,0,im.width,im.height))
 im=im.crop(im.getchannel('A').point(lambda a:255 if a>128 else 0).getbbox())
 scale=min(900/im.width,900/im.height)
 im=im.resize((round(im.width*scale),round(im.height*scale)),Image.Resampling.LANCZOS)
 canvas=Image.new('RGBA',(1024,1024));canvas.alpha_composite(im,((1024-im.width)//2,968-im.height))
 target=root/(entry['name']+'.png');canvas.save(target)
 assert hashlib.sha256(target.read_bytes()).hexdigest()==entry['masterSha256'],target
print('Four coherent full portraits reproduced; no internal crop, repair or assembly.')
