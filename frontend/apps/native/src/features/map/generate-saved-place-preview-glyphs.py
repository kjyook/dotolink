"""Generate zero-provider preview glyphs from the repository's Kakao font.

Run with Python, Pillow and NumPy; output is a data URL, never a remote font URL.
The subset only covers the synthetic preview labels. Product glyphs are unchanged.
"""

import base64
import hashlib
import json
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw, ImageFont

HERE = Path(__file__).resolve().parent
FONT = HERE.parents[2] / "assets/fonts/KakaoOTFBold.otf"
LABELS = "0123456789 느린오후초록카페동네전시주말팝업목록용장소민트식당작은가게주민센터안심병원학교산책길호수"


def varint(value):
    result = bytearray()
    while value > 127:
        result.append((value & 127) | 128)
        value >>= 7
    result.append(value)
    return bytes(result)


def number(tag, value, signed=False):
    if signed:
        value = (value << 1) ^ (value >> 31)
    return varint(tag << 3) + varint(value)


def data(tag, value):
    return varint((tag << 3) | 2) + varint(len(value)) + value


font = ImageFont.truetype(str(FONT), 24)
glyphs = []
for character in sorted(set(LABELS)):
    left, top, right, bottom = font.getbbox(character, anchor="ls")
    width, height = right - left, bottom - top
    mask = Image.new("L", (width + 6, height + 6))
    ImageDraw.Draw(mask).text((3 - left, 3 - top), character, font=font, fill=255, anchor="ls")
    alpha = np.array(mask, dtype=float) / 255
    inside = alpha >= 0.5
    points = np.indices(alpha.shape).reshape(2, -1).T
    distance = np.full(alpha.shape, 8.0)
    if inside.any():
        for position in points:
            other = points[inside.ravel() != inside[tuple(position)]]
            if len(other):
                distance[tuple(position)] = np.sqrt(((other - position) ** 2).sum(axis=1).min())
    distance[inside] *= -1
    edge = (alpha > 0) & (alpha < 1)
    distance[edge] = 0.5 - alpha[edge]
    bitmap = np.clip(np.round(255 * (1 - (distance / 8 + 0.25))), 0, 255).astype("uint8")
    glyph = b"".join((number(1, ord(character)), data(2, bitmap.tobytes()), number(3, width),
                      number(4, height), number(5, left, True), number(6, -top, True),
                      number(7, round(font.getlength(character)))))
    glyphs.append(data(3, glyph))

stack = data(1, b"Noto Sans Bold") + data(2, b"preview-subset") + b"".join(glyphs)
output = {
    "source": "assets/fonts/KakaoOTFBold.otf",
    "sha256": hashlib.sha256(FONT.read_bytes()).hexdigest(),
    "characters": "".join(sorted(set(LABELS))),
    "dataUrl": "data:application/x-protobuf;base64," + base64.b64encode(data(1, stack)).decode(),
}
(HERE / "saved-place-preview-glyphs.json").write_text(json.dumps(output, ensure_ascii=False, indent=2) + "\n")
