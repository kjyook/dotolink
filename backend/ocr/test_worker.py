"""Run inside the built Backend image with no network and a read-only root."""

import hashlib
import io
import json
import os
import runpy
import subprocess
import unittest
from pathlib import Path

import numpy as np
import yaml
from PIL import Image, ImageDraw, ImageFont


ROOT = Path("/app/ocr")
worker = runpy.run_path(str(ROOT / "worker.py"))
Line = worker["Line"]
COMMAND = [str(ROOT / "venv/bin/python"), "-I", "-B", str(ROOT / "worker.py")]


def rectangle(left, top, right, bottom):
    return (left, top), (right, top), (right, bottom), (left, bottom)


def encode(image, kind="PNG", **options):
    with io.BytesIO() as buffer:
        image.save(buffer, format=kind, **options)
        return buffer.getvalue()


def child(data):
    return subprocess.run(COMMAND, input=data, capture_output=True, timeout=20,
                          env={"LANG": "C.UTF-8", "OPENBLAS_NUM_THREADS": "1"})


class WorkerTest(unittest.TestCase):
    def test_packaged_models_and_dictionary_match_lock(self):
        lock = json.loads((ROOT / "models.lock.json").read_text(encoding="utf-8"))
        models = ROOT / "models"
        self.assertTrue((models / "LICENSE").is_file())
        for role, entry in lock.items():
            for name, expected in entry["files"].items():
                path = models / role / name
                self.assertFalse(path.stat().st_mode & 0o222)
                self.assertEqual(expected["bytes"], path.stat().st_size)
                with path.open("rb") as artifact:
                    self.assertEqual(expected["sha256"], hashlib.file_digest(artifact, "sha256").hexdigest())
        rec = models / "recognizer"
        characters = yaml.safe_load((rec / "inference.yml").read_bytes())["PostProcess"]["character_dict"]
        self.assertEqual(characters, (rec / "keys.txt").read_text(encoding="utf-8").splitlines())

    def test_detect_only_full_image_when_text_is_sufficient(self):
        image = np.zeros((100, 120, 3), dtype=np.uint8)
        initial = [
            Line("피나무 카페", rectangle(4, 2, 25, 12)),
            Line("바로 주문하세요", rectangle(4, 20, 25, 30)),
            Line("카드로 결제", rectangle(4, 35, 25, 45)),
        ]
        calls = []

        def infer(pixels):
            calls.append(pixels.shape)
            return initial

        self.assertEqual((initial, 0, 0), worker["analyze"](image, infer))
        self.assertEqual([(100, 120, 3)], calls)

    def test_address_triggers_ordered_crops_and_uses_later_complete_values(self):
        image = np.zeros((100, 120, 3), dtype=np.uint8)
        image[:, :, 0] = np.arange(120)
        image[:, :, 1] = np.arange(100)[:, None]
        calls = []

        def infer(pixels):
            x, y, _ = map(int, pixels[0, 0])
            height, width = pixels.shape[:2]
            calls.append((x, y, width, height))
            pass_number = len(calls) - 1
            if pass_number == 0:
                return [
                    Line("테헤란로 17", rectangle(57, 47, 63, 53)),
                    Line("테헤란로 19", rectangle(9, 75, 40, 83)),
                ]
            if pass_number == 6:
                return [Line("테헤란로 11", rectangle(57-x, 47-y, 63-x, 53-y), complete=False)]
            return [Line("테헤란로 10", rectangle(57-x, 47-y, 63-x, 53-y))]

        lines, crops, conflicts = worker["analyze"](image, infer)
        self.assertEqual(6, crops)
        self.assertEqual(1, conflicts)
        self.assertEqual(["테헤란로 10", "테헤란로 19"], [line.text for line in lines])
        self.assertEqual(5, lines[0].crop)
        self.assertEqual(rectangle(57, 47, 63, 53), lines[0].polygon)
        self.assertEqual(
            [(0, 0, 120, 100), (0, 0, 120, 55), (0, 45, 120, 55),
             (0, 0, 66, 55), (54, 0, 66, 55), (0, 45, 66, 55), (54, 45, 66, 55)], calls
        )

    def test_standalone_road_name_is_an_address_cue_without_a_number(self):
        image = np.zeros((100, 120, 3), dtype=np.uint8)
        road = Line("세종대로", rectangle(4, 2, 25, 12))
        calls = 0

        def infer(_):
            nonlocal calls
            calls += 1
            return [road] if calls == 1 else []

        self.assertEqual(([road], 6, 0), worker["analyze"](image, infer))
        self.assertEqual(7, calls)

    def test_empty_original_retries_and_ambiguous_match_keeps_distinct_evidence(self):
        image = np.zeros((100, 120, 3), dtype=np.uint8)
        self.assertEqual(([], 6, 0), worker["analyze"](image, lambda _: []))
        bounds = rectangle(1, 1, 30, 10)
        lines = [Line("테헤란로 17", bounds), Line("테헤란로 18", bounds)]
        replacement = Line("테헤란로 10", bounds, crop=1)
        self.assertEqual(0, worker["merge"](lines, lines.copy(), [replacement]))
        self.assertEqual(3, len(lines))

    def test_numbered_branch_conflict_requires_the_same_text_anchor_and_region(self):
        bounds = rectangle(4, 2, 50, 12)
        different_region = rectangle(4, 30, 50, 40)
        lines = [Line("피나무 카페 1호점", bounds), Line("피나무 카페 2호점", different_region)]
        replacement = Line("피나무 카페 7호점", bounds, crop=1)
        self.assertEqual(1, worker["merge"](lines, lines.copy(), [replacement]))
        self.assertEqual(["피나무 카페 7호점", "피나무 카페 2호점"], [line.text for line in lines])

    def test_later_matches_cannot_move_outside_the_first_observation_region(self):
        lines = [Line("피나무 카페 1호점", rectangle(1, 2, 31, 12))]
        anchors = lines.copy()
        overlap = Line("피나무 카페 2호점", rectangle(11, 2, 41, 12), crop=1)
        different_region = Line("피나무 카페 3호점", rectangle(21, 2, 51, 12), crop=2)
        self.assertEqual(1, worker["merge"](lines, anchors, [overlap]))
        self.assertEqual(0, worker["merge"](lines, anchors, [different_region]))
        self.assertEqual([overlap, different_region], lines)

    def test_rejects_unsupported_animated_and_excessive_dimensions(self):
        image = Image.new("RGB", (64, 64))
        second = Image.new("RGB", image.size, "white")
        inputs = [
            b"https://invalid.example/image.png",
            encode(image, "GIF"),
            encode(image, "PNG", save_all=True, append_images=[second]),
            encode(image, "WEBP", save_all=True, append_images=[second]),
            encode(Image.new("RGB", (8193, 1))),
            encode(Image.new("RGB", (8000, 4001))),
        ]
        for data in inputs:
            result = child(data)
            self.assertEqual((2, b""), (result.returncode, result.stdout))

    def test_real_korean_inference_uses_only_packaged_models(self):
        font_path = os.environ["OCR_TEST_FONT"]
        image = Image.new("RGB", (1250, 850), "white")
        draw = ImageDraw.Draw(image)
        font = ImageFont.truetype(font_path, 72)
        draw.text((140, 110), "피나무 카페", font=font, fill="black")
        draw.text((140, 240), "테헤란로 17", font=font, fill="black")
        result = child(encode(image))
        self.assertEqual((0, b""), (result.returncode, result.stderr))
        payload = json.loads(result.stdout)
        self.assertEqual((1250, 850, 6), (payload["width"], payload["height"], payload["cropCount"]))
        self.assertIn("피나무 카페", [line["text"] for line in payload["lines"]])
        address = next(line for line in payload["lines"] if line["text"] == "테헤란로 17")
        self.assertTrue(address["complete"])
        self.assertTrue(all(100 < x < 550 and 210 < y < 350 for x, y in address["polygon"]))

        blank = child(encode(Image.new("RGB", (200, 160), "white"), "JPEG"))
        self.assertEqual(0, blank.returncode)
        self.assertEqual(([], 6), (json.loads(blank.stdout)["lines"], json.loads(blank.stdout)["cropCount"]))


if __name__ == "__main__":
    unittest.main()
