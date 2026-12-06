"""Build-only fetch of immutable PaddlePaddle artifacts."""

import hashlib
import json
import subprocess
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parent


def fetch(url, target, limit):
    subprocess.run(
        ["curl", "--fail", "--silent", "--show-error", "--location",
         "--proto", "=https", "--proto-redir", "=https", "--max-redirs", "5",
         "--connect-timeout", "10", "--max-time", "120", "--max-filesize", str(limit),
         "--output", str(target), url],
        check=True,
    )


def main():
    lock = json.loads((ROOT / "models.lock.json").read_text(encoding="utf-8"))
    for role, model in lock.items():
        directory = ROOT / "models" / role
        directory.mkdir(parents=True)
        repository = f"https://huggingface.co/{model['repository']}"
        revision = model["revision"]
        card = directory / "README.md"
        fetch(f"{repository}/raw/{revision}/README.md", card, 64 * 1024)
        parts = card.read_text(encoding="utf-8").split("---", 2)
        if len(parts) != 3 or parts[0] or yaml.safe_load(parts[1])["license"] != model["license"].lower():
            raise ValueError(f"{role} license mismatch")
        for name, expected in model["files"].items():
            target = directory / name
            fetch(f"{repository}/resolve/{revision}/{name}", target, expected["bytes"])
            with target.open("rb") as artifact:
                checksum = hashlib.file_digest(artifact, "sha256").hexdigest()
            if target.stat().st_size != expected["bytes"] or checksum != expected["sha256"]:
                raise ValueError(f"{role}/{name} content mismatch")

    recognizer = ROOT / "models" / "recognizer"
    config = yaml.safe_load((recognizer / "inference.yml").read_bytes())
    characters = config["PostProcess"]["character_dict"]
    if not characters or any(not isinstance(c, str) or not c or "\n" in c or "\r" in c for c in characters):
        raise ValueError("invalid recognizer CTC dictionary")
    (recognizer / "keys.txt").write_text("\n".join(characters) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
