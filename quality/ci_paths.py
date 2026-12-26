"""Determine which CI checks consume the files in a repository change."""

from pathlib import PurePosixPath


TOOLING = frozenset({"tooling"})
FRONTEND = TOOLING | {"frontend", "user", "admin", "metrics"}
BACKEND = TOOLING | {"backend", "metrics"}
ALL_AREAS = FRONTEND | BACKEND

# The frontend contract commands and Node tests read these backend artifacts.
BACKEND_API_CONTRACTS = (
    "backend/backend-app/src/main/resources/static/openapi.",
    "backend/backend-app/src/test/resources/contracts/",
)
MIGRATIONS = "backend/database-migrations/src/main/resources/db/migration/"
CITATION_CASES = "backend/qa/src/test/resources/citation-cases.tsv"
DESIGN_FIXTURE = "docs/design/implementation-plan/iteration-03/contract-fixtures.json"

DEMO = "backend/maintenance/src/main/resources/demo/"
BENCHMARK_PROMPT = "experiments/rag-mvp/benchmark/question.txt"
EXPERIMENTS = ("experiments/rag-mvp/", "experiments/rag-mvp-elasticsearch/")


def runtime_asset(path: str, suffix: str) -> bool:
    """Data consumed outside the source builds gets its own lightweight integrity check."""
    if path.startswith(DEMO + "academy/"):
        return suffix == ".md" and not path.lower().endswith("/readme.md")
    if path.startswith((DEMO + "assets/", DEMO + "covers/", DEMO + "qa/")):
        return suffix in {".png", ".jpg", ".jpeg", ".pdf", ".docx", ".xlsx", ".pptx"}
    if path.startswith("frontend/apps/user-web/public/"):
        return suffix == ".png"
    if path == BENCHMARK_PROMPT:
        return True
    if path.startswith("loadtest/resources/prompts/"):
        return suffix in {".txt", ".mustache"}
    return path.startswith(EXPERIMENTS) and (
        ("/resources/corpus/" in path and suffix == ".md") or
        ("/resources/prompts/" in path and suffix in {".txt", ".st"})
    )


# These files are not application source, even inside a build or test directory.
DOCUMENT_SUFFIXES = {
    ".md", ".mdx", ".markdown", ".rst", ".adoc", ".tex", ".puml", ".plantuml", ".drawio", ".mmd",
    ".png", ".jpg", ".jpeg", ".svg", ".webp", ".gif", ".ico", ".avif", ".bmp", ".tif", ".tiff", ".heic",
    ".pdf", ".doc", ".docx", ".odt", ".ppt", ".pptx", ".xls", ".xlsx", ".ods",
    ".txt", ".csv", ".woff", ".woff2", ".ttf", ".otf", ".mp3", ".mp4", ".webm",
}


def path_areas(path: str) -> frozenset[str]:
    if any(part in {"", ".", ".."} for part in path.split("/")) or "\\" in path:
        return ALL_AREAS
    file = PurePosixPath(path)
    if path in {"quality/check_resources.py", DEMO + "qa/replay-inputs.json"}:
        return TOOLING
    if path == DESIGN_FIXTURE:
        return TOOLING | {"frontend"}
    if path.startswith(("docs/", "bits/")):
        return frozenset()
    if runtime_asset(path, file.suffix.lower()):
        return TOOLING
    if file.suffix.lower() in DOCUMENT_SUFFIXES and file.name not in {"requirements.txt", "CMakeLists.txt"}:
        return frozenset()
    if path.startswith(BACKEND_API_CONTRACTS):
        return ALL_AREAS
    if path.startswith(MIGRATIONS) or path == CITATION_CASES:
        return BACKEND | {"frontend"}
    if path.startswith("backend/"):
        return BACKEND
    if path.startswith("frontend/apps/user-web/"):
        return FRONTEND - {"admin"}
    if path.startswith("frontend/apps/admin-web/"):
        return FRONTEND - {"user"}
    if path.startswith("frontend/"):
        return FRONTEND
    if path.startswith("scripts/dev/") or path in {
        ".node-version", "scripts/dev.sh", "scripts/dev.ps1",
    }:
        return FRONTEND - {"metrics"}
    if path in {"Jenkinsfile", "quality/ci_paths.py", "quality/test_ci_paths.py"} or path.startswith("scripts/deploy/"):
        return TOOLING
    if path == "scripts/test-search-rabbit-acceptance.sh":
        return BACKEND - {"metrics"}
    return ALL_AREAS


def changed_areas(paths: list[str]) -> set[str]:
    """Combine all affected jobs. A rename must supply its old and new paths."""
    result = set()
    for path in paths:
        result.update(path_areas(path))
    return result
