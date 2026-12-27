"""Check references between packaged resources without building either application."""

import hashlib
import json
from pathlib import Path
import re
import sys

from ci_paths import BENCHMARK_PROMPT, DEMO, EXPERIMENTS, runtime_asset


ROOT = Path(__file__).resolve().parents[1]
BUNDLE = ROOT / DEMO
RECEIPT = BUNDLE / "qa/replay-inputs.json"


def content(path: Path, root: Path = ROOT) -> bytes:
    if path.is_symlink() or path.resolve() != path or not path.is_relative_to(root):
        raise ValueError(f"Invalid runtime resource: {path}")
    data = path.read_bytes()
    if not data:
        raise ValueError(f"Empty runtime resource: {path.relative_to(root)}")
    if path.suffix in {".txt", ".md"}:
        return data.decode("utf-8").replace("\r\n", "\n").encode()
    return data


def image(path: Path):
    data = content(path)
    signature = b"\x89PNG\r\n\x1a\n" if path.suffix == ".png" else b"\xff\xd8\xff"
    if not data.startswith(signature):
        raise ValueError(f"Invalid image: {path.relative_to(ROOT)}")


def replay_inputs():
    paths = []
    for catalog in sorted((BUNDLE / "academy").glob("*/catalog.json")):
        for course in json.loads(catalog.read_text(encoding="utf-8")):
            image(BUNDLE / "covers" / (course["key"] + ".jpg"))
            for chapter in course["chapters"]:
                for section in chapter["sections"]:
                    file = Path(section["file"])
                    if file.name != str(file) or file.suffix != ".md":
                        raise ValueError(f"Invalid section reference in {catalog}")
                    paths.append(catalog.parent / file)
    for directory in ("assets", "qa"):
        paths.extend(path for path in (BUNDLE / directory).iterdir()
                     if runtime_asset(path.relative_to(ROOT).as_posix(), path.suffix.lower()))
    # Bind each independently replaceable package to its offline capture, regardless of checkout EOLs.
    for group in ("academy", "assets", "qa"):
        digest = hashlib.sha256()
        for path in sorted(p for p in paths if p.is_relative_to(BUNDLE / group)):
            digest.update(path.relative_to(BUNDLE).as_posix().encode() + b"\0")
            digest.update(hashlib.sha256(content(path)).digest())
        yield group, digest.hexdigest()


# ReplayPrompts and the Rust driver share inputs. Both RAG prototypes have the same render contract.
REPLAY_TEXT = ("answer", "conflict", "control-document", "copy-system", "decoy", "failure",
               "plan", "practice", "primary-document", "question", "reasoning", "record-system", "title")
REPLAY_TEMPLATES = {"record-question.mustache": {"primary", "control", "question"}}
RAG_TEMPLATES = {
    "image.st": {"markers", "locator"},
    "marker.st": {"reference", "nonce"},
    "material.st": {"title", "section", "text"},
    "passage.st": {"marker", "material"},
    "question.st": {"question", "context"},
}


def read_prompt(folder, name):
    path = folder / name
    text = content(path, folder).decode("utf-8").strip()
    if not text or "\0" in text:
        raise ValueError(f"Invalid prompt: {path}")
    return text


def verify_templates(folder, templates):
    for name, fields in templates.items():
        text = read_prompt(folder, name)
        pattern = r"\{\{\s*(\w+)\s*\}\}" if name.endswith(".mustache") else r"\{(\w+)\}"
        if set(re.findall(pattern, text)) != fields or re.search(r"[{}]", re.sub(pattern, "", text)):
            raise ValueError(f"Invalid template parameters: {folder / name}, expected {sorted(fields)}")


def verify_prompts(root):
    read_prompt(root, BENCHMARK_PROMPT)
    replay = root / "loadtest/resources/prompts"
    texts = {name: read_prompt(replay, name + ".txt") for name in REPLAY_TEXT}
    plan = json.loads(texts["plan"])
    queries = plan.get("subqueries") if isinstance(plan, dict) else None
    if not isinstance(queries, list) or not queries or any(
        not isinstance(item, dict) or not isinstance(item.get("query"), str) or not item["query"].strip()
        for item in queries
    ):
        raise ValueError(f"Invalid subqueries in {replay / 'plan.txt'}")
    verify_templates(replay, REPLAY_TEMPLATES)
    for app in EXPERIMENTS:
        folder = root / app / "server/src/main/resources/prompts"
        for name in ("system.txt", "empty.txt"):
            read_prompt(folder, name)
        verify_templates(folder, RAG_TEMPLATES)


def verify_resources():
    public = ROOT / "frontend/apps/user-web/public"
    for icon in json.loads((public / "manifest.webmanifest").read_text(encoding="utf-8"))["icons"]:
        image(public / icon["src"].lstrip("/"))
    verify_prompts(ROOT)
    for app in EXPERIMENTS:
        folder = ROOT / app / "server/src/main/resources/corpus"
        files = list(folder.glob("*.md"))
        if not files or any(not content(file).strip() for file in files):
            raise ValueError(f"Missing or blank resources under {folder.relative_to(ROOT)}")


if __name__ == "__main__":
    verify_resources()
    inputs = dict(replay_inputs())
    if sys.argv[1:] == ["--record"]:
        RECEIPT.write_text(json.dumps(inputs, indent=2) + "\n", encoding="utf-8")
    elif sys.argv[1:]:
        sys.exit("Usage: python3 quality/check_resources.py [--record]")
    else:
        recorded = json.loads(RECEIPT.read_text(encoding="utf-8"))
        for name, current in inputs.items():
            if recorded.get(name) != current:
                sys.exit(f"Offline replay no longer matches {DEMO}{name}/. See {DEMO}qa/README.md.")
    print("Checked replay inputs, cover references, PWA icons and prompt resources.")
