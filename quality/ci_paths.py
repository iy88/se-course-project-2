"""Determine which CI checks consume the files in a repository change."""

from pathlib import PurePosixPath


FRONTEND = frozenset({"frontend", "user", "admin", "metrics"})
BACKEND = frozenset({"backend", "metrics"})
ALL_AREAS = FRONTEND | BACKEND

# The frontend contract commands and Node tests read these backend artifacts.
BACKEND_API_CONTRACTS = (
    "backend/backend-app/src/main/resources/static/openapi.",
    "backend/backend-app/src/test/resources/contracts/",
)
MIGRATIONS = "backend/database-migrations/src/main/resources/db/migration/"
CITATION_CASES = "backend/qa/src/test/resources/citation-cases.tsv"
OBSERVATION_CHART = "backend/maintenance/src/main/resources/demo/qa/observation-chart.png"
DEMO_COVERS = "backend/maintenance/src/main/resources/demo/covers/"

# The contract consistency tests read these test case documents directly.
CONTRACT_TEST_CASES = {
    "docs/design/test-cases/TASK-001-详细设计验证.md",
    "docs/design/test-cases/LLM额度管理.md",
}
DOCUMENT_SUFFIXES = {
    ".md", ".rst", ".puml", ".png", ".jpg", ".jpeg", ".svg", ".pdf", ".version",
}


def document_areas(path: str) -> frozenset[str]:
    name = PurePosixPath(path).name
    if (
        path in CONTRACT_TEST_CASES
        or path.startswith("docs/design/implementation-plan/") and "contract" in name
        or path.startswith("docs/design/detailed-design/") and ("接口" in name or "契约" in name)
        or path == "docs/接口与关键设计说明书.md"
    ):
        return frozenset({"frontend", "metrics"})
    if "部署" in name or "质量门禁" in name:
        return frozenset({"metrics"})
    if (
        PurePosixPath(path).suffix in DOCUMENT_SUFFIXES
        or path.startswith("docs/appendices/prototype/")
        or path == "docs/design/拼合清单.json"
    ):
        return frozenset()
    return ALL_AREAS


def path_areas(path: str) -> frozenset[str]:
    if any(part in {"", ".", ".."} for part in path.split("/")) or "\\" in path:
        return ALL_AREAS
    if path.startswith(BACKEND_API_CONTRACTS):
        return ALL_AREAS
    if path.startswith(MIGRATIONS) or path == CITATION_CASES:
        return BACKEND | {"frontend"}
    if path == OBSERVATION_CHART:
        # qa-production.spec.mjs supplies this image to the attachment and retry tests.
        return BACKEND | {"frontend", "user"}
    if path.startswith(DEMO_COVERS):
        # Both apps' screenshot projects consume the same demo cover files.
        return ALL_AREAS
    if path.startswith("backend/"):
        return BACKEND
    if path.startswith("frontend/apps/user-web/"):
        return frozenset({"frontend", "user", "metrics"})
    if path.startswith("frontend/apps/admin-web/"):
        return frozenset({"frontend", "admin", "metrics"})
    if path.startswith(("frontend/", "scripts/dev/")) or path in {
        ".node-version", "scripts/dev.sh", "scripts/dev.ps1",
    }:
        return FRONTEND
    # The metrics job runs both the path classifier tests and release tooling tests.
    if path in {"Jenkinsfile", "quality/ci_paths.py", "quality/test_ci_paths.py"} or path.startswith("scripts/deploy/"):
        return frozenset({"metrics"})
    if path == "scripts/test-search-rabbit-acceptance.sh":
        return BACKEND
    if path.startswith(("docs/", "bits/")):
        return document_areas(path)
    if path in {"README.md", "scripts/README.md", "quality/README.md", "scripts/acceptance/README.md"}:
        return frozenset()
    return ALL_AREAS


def changed_areas(paths: list[str]) -> set[str]:
    """Combine all affected jobs. A rename must supply its old and new paths."""
    result = set()
    for path in paths:
        result.update(path_areas(path))
    return result
