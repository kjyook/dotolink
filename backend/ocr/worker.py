"""One image in, one bounded JSON response out. Invoked only by the Worker adapter."""

import json
import re
import sys
import unicodedata
from dataclasses import dataclass, replace
from pathlib import Path


MODELS = Path(__file__).resolve().parent / "models"
MAX_IMAGE_BYTES = 8 * 1024 * 1024
MAX_PIXELS = 32_000_000
MAX_SIDE = 8192
MAX_RESPONSE_BYTES = 2 * 1024 * 1024
MAX_LINES = 3000
MAX_RECOGNITION_ASPECT = 20

ROAD = r"[가-힣A-Za-z0-9·]+(?:대로|로|길)"
LOT = r"[가-힣A-Za-z0-9·]+(?:동|읍|면|리|가)"
REGION = r"[가-힣]{2,}(?:특별시|광역시|특별자치시|특별자치도|도|시|군|구|읍|면|동)"
ADDRESS_CUE = re.compile(
    rf"(?:{ROAD}|{LOT})\s*(?:산\s*)?\d"
    rf"|{REGION}\s+{ROAD}(?=\s|$)"
    r"|^[가-힣A-Za-z0-9·]+(?:대로|길)$"
    r"|(?:^|\s)(?:주소|도로명|지번)\s*[:：]"
)
ADDRESS_VALUE = re.compile(
    rf"^(?P<field>.*(?:{ROAD}|{LOT})\s*(?:산\s*)?)(?:\d+(?:\s*-\s*\d+)?)(?P<units>(?:\s+[\w가-힣]+)?(?:\s*\d+\s*[층호])*)$"
)
FORMATS = {"JPEG", "PNG", "WEBP"}


@dataclass(frozen=True)
class Line:
    text: str
    polygon: tuple
    crop: int = 0
    complete: bool = True

    def translated(self, x, y, crop):
        return replace(self, polygon=tuple((px + x, py + y) for px, py in self.polygon), crop=crop)


class InvalidImage(ValueError):
    pass


def decode(data):
    import io

    import cv2
    import numpy as np
    from PIL import Image

    if not 0 < len(data) <= MAX_IMAGE_BYTES:
        raise InvalidImage
    try:
        with Image.open(io.BytesIO(data), formats=sorted(FORMATS)) as header:
            width, height = header.size
            if (not 0 < width <= MAX_SIDE or not 0 < height <= MAX_SIDE
                    or width * height > MAX_PIXELS or getattr(header, "n_frames", 1) != 1):
                raise InvalidImage
            header.verify()
        image = cv2.imdecode(np.frombuffer(data, dtype=np.uint8), cv2.IMREAD_COLOR | cv2.IMREAD_IGNORE_ORIENTATION)
    except (OSError, ValueError, SyntaxError, Image.DecompressionBombError, cv2.error):
        raise InvalidImage from None
    if image is None or image.shape[:2] != (height, width):
        raise InvalidImage
    return image


def load_engine():
    import cv2
    import numpy as np
    import yaml
    from omegaconf import OmegaConf
    from onnxruntime import InferenceSession, SessionOptions
    from rapidocr.ch_ppocr_det.main import TextDetector
    from rapidocr.ch_ppocr_det.utils import DBPostProcess, DetPreProcess
    from rapidocr.ch_ppocr_rec.main import TextRecognizer
    from rapidocr.ch_ppocr_rec.typings import TextRecInput
    from rapidocr.utils.process_img import get_rotate_crop_image
    from rapidocr.utils.log import logger
    from rapidocr.utils.typings import EngineType, LangRec

    class LocalRecognizer(TextRecognizer):
        def get_character_dict(self, cfg):
            # Resolve only the CTC dictionary generated from the locked Paddle YAML.
            return None, cfg.rec_keys_path

    logger.disabled = True
    cv2.setNumThreads(1)
    options = SessionOptions()
    options.intra_op_num_threads = 2
    options.inter_op_num_threads = 1
    options.log_severity_level = 4
    options.enable_cpu_mem_arena = False

    detector = MODELS / "detector"
    recognizer = MODELS / "recognizer"
    configuration = yaml.safe_load((detector / "inference.yml").read_bytes())
    operations = configuration["PreProcess"]["transform_ops"]
    normalization = next(op["NormalizeImage"] for op in operations if "NormalizeImage" in op)
    if (operations[0]["DecodeImage"]["img_mode"] != "BGR"
            or normalization["scale"] != "1./255." or normalization["order"] != "hwc"):
        raise ValueError("unexpected detector normalization")
    preprocess = DetPreProcess(960, "max", normalization["mean"], normalization["std"])
    postprocess = DBPostProcess(
        **{key: configuration["PostProcess"][key] for key in
           ("thresh", "box_thresh", "unclip_ratio", "max_candidates")},
        use_dilation=False,
    )
    detection = InferenceSession(str(detector / "inference.onnx"), options, providers=["CPUExecutionProvider"])
    recognition = InferenceSession(str(recognizer / "inference.onnx"), options, providers=["CPUExecutionProvider"])
    recognize = LocalRecognizer(OmegaConf.create({
        "engine_type": EngineType.ONNXRUNTIME,
        "lang_type": LangRec.KOREAN,
        "font_path": None,
        "session": recognition,
        "rec_keys_path": str(recognizer / "keys.txt"),
        "rec_batch_num": 1,
        "rec_img_shape": [3, 48, 320],
    }, flags={"allow_objects": True}))
    detector_input = detection.get_inputs()[0].name

    def infer(image):
        height, width = image.shape[:2]
        tensor = preprocess(image)
        if tensor is None:
            return []
        prediction = detection.run(None, {detector_input: tensor})[0]
        boxes, _ = postprocess(prediction, (height, width))
        lines = []
        for box in TextDetector.sorted_boxes(boxes):
            box = np.clip(box, (0, 0), (width - 1, height - 1)).astype(np.float32)
            if cv2.contourArea(box) <= 0:
                continue
            crop = get_rotate_crop_image(image, box)
            if crop.size == 0:
                continue
            # RapidOCR otherwise sizes its CTC tensor from the full line aspect ratio.
            max_width = crop.shape[0] * MAX_RECOGNITION_ASPECT
            if crop.shape[1] > max_width:
                crop = cv2.resize(crop, (max_width, crop.shape[0]), interpolation=cv2.INTER_AREA)
            result = recognize(TextRecInput(img=crop))
            value = unicodedata.normalize("NFC", " ".join(result.txts[0].split())) if result.txts else ""
            if not any(character.isalnum() for character in value):
                continue
            polygon = tuple((int(x), int(y)) for x, y in box)
            complete = all(0 < x < width - 1 and 0 < y < height - 1 for x, y in polygon)
            lines.append(Line(value, polygon, complete=complete))
        return lines

    return infer


def crop_rectangles(width, height):
    w, h = (55 * width + 99) // 100, (55 * height + 99) // 100
    return (
        (0, 0, width, h),
        (0, height - h, width, height),
        (0, 0, w, h),
        (width - w, 0, width, h),
        (0, height - h, w, height),
        (width - w, height - h, width, height),
    )


def item_key(line):
    normalized = " ".join(line.text.split()).casefold()
    address = ADDRESS_VALUE.fullmatch(normalized)
    if address:
        # A stable road/lot prefix and unit labels identify the same address item.
        return "address", address["field"].strip(), re.sub(r"\d+", "#", address["units"])
    # Preserve the surrounding words and slot positions for numbered items such as branch names.
    if re.search(r"[가-힣a-z]{2,}", normalized):
        return "text", re.sub(r"\d+", "#", normalized)
    return "text", normalized


def overlap(first, second):
    import cv2
    import numpy as np

    a, b = np.array(first.polygon, dtype=np.float32), np.array(second.polygon, dtype=np.float32)
    if not cv2.isContourConvex(a) or not cv2.isContourConvex(b):
        return False
    intersection, _ = cv2.intersectConvexConvex(a, b)
    return intersection > 0 and 3 * intersection >= cv2.contourArea(a) + cv2.contourArea(b)


def merge(lines, anchors, candidates):
    groups = {}
    for index, line in enumerate(lines):
        if line.complete:
            groups.setdefault(item_key(line), []).append(index)

    matches = []
    use_counts = {}
    for candidate in candidates:
        options = [
            index for index in groups.get(item_key(candidate), ())
            if overlap(candidate, lines[index])
            and (lines[index] is anchors[index] or overlap(candidate, anchors[index]))
        ]
        matches.append(options)
        for index in options:
            use_counts[index] = use_counts.get(index, 0) + 1

    conflicts = 0
    for candidate, options in zip(candidates, matches, strict=True):
        if len(options) == 1 and use_counts[options[0]] == 1:
            index = options[0]
            conflicts += lines[index].text != candidate.text
            lines[index] = candidate
        else:
            lines.append(candidate)
            anchors.append(candidate)
    return conflicts


def analyze(image, infer):
    lines = infer(image)
    # Keep the first footprint so later passes cannot walk a match across the image.
    anchors = lines.copy()
    conflicts = 0
    crop_count = 0
    if not any(line.complete for line in lines) or any(ADDRESS_CUE.search(line.text) for line in lines):
        height, width = image.shape[:2]
        for crop_count, (left, top, right, bottom) in enumerate(crop_rectangles(width, height), start=1):
            candidates = [
                line.translated(left, top, crop_count)
                for line in infer(image[top:bottom, left:right])
                if line.complete
            ]
            conflicts += merge(lines, anchors, candidates)
            if len(lines) > MAX_LINES:
                raise ValueError("line limit")
    return lines, crop_count, conflicts


def main():
    try:
        image = decode(sys.stdin.buffer.read(MAX_IMAGE_BYTES + 1))
    except InvalidImage:
        return 2
    try:
        lines, crop_count, conflicts = analyze(image, load_engine())
        height, width = image.shape[:2]
        result = {
            "width": width,
            "height": height,
            "cropCount": crop_count,
            "conflicts": conflicts,
            "lines": [vars(line) for line in lines],
        }
        output = json.dumps(result, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        if len(output) > MAX_RESPONSE_BYTES:
            return 1
        sys.stdout.buffer.write(output)
        sys.stdout.buffer.flush()
        return 0
    except Exception:
        # The caller receives a closed status, never a traceback or recognized content.
        return 1


if __name__ == "__main__":
    sys.exit(main())
