#!/usr/bin/env bash
set -euo pipefail

cd "$(dirname "$0")/.."

maven() (
    cd backend
    ./mvnw -B -ntp "$@"
)

usage() {
    echo "Usage: $0 test SHARD [MAVEN_ARGUMENT ...] | aggregate | summary SHARD [...]" >&2
    exit 2
}

test_shard() {
    local shard=$1 tests modules
    shift
    tests=$(python3 quality/backend_shards.py "$shard")
    modules=$(python3 quality/backend_shards.py --modules "$shard")

    # Reactor dependencies build in the same invocation. Only modules with
    # matching fully qualified test names execute any selected tests.
    if [[ "$shard" == unit ]]; then
        maven -T 2 -pl "$modules" -am test \
            "-Dtest=$tests" -Dsurefire.failIfNoSpecifiedTests=false "$@"
    else
        maven -T 2 -pl "$modules" -am -Pintegration \
            test-compile failsafe:integration-test failsafe:verify \
            "-Dit.test=$tests" -Dfailsafe.failIfNoSpecifiedTests=false \
            -Dbackend.it.parallelism=2 "$@"
    fi
}

coverage_report() {
    local phase=$1 data=$2
    shift 2
    maven -T 2 -pl coverage-report -am "$phase" \
        "-Dcoverage.aggregate.phase=$phase" "-Dcoverage.aggregate.data=$data" "$@"
}

coverage_summary() {
    local shard
    # Aggregate has already built the reactor classes. Report each shard
    # against those classes without running compilation again.
    for shard in "$@"; do
        python3 quality/backend_shards.py --modules "$shard" >/dev/null
        coverage_report validate "target/jacoco-$shard.exec" -q \
            "-Dcoverage.aggregate.directory=$PWD/backend/coverage-report/target/site/jacoco-$shard"
    done

    PYTHONPATH="$PWD/quality" python3 - "$@" <<'PY'
import os
from pathlib import Path
import sys
from xml.etree import ElementTree as ET

from check_coverage import BACKEND, EXCLUDED, REPORT, measure, scopes

pom = ET.parse(BACKEND / "pom.xml")
modules = {module.text for module in pom.findall("./{*}modules/{*}module")} - EXCLUDED
rows = ["### JaCoCo coverage by shard", "", "| Shard | Lines | Branches |", "| --- | ---: | ---: |"]
for shard in sys.argv[1:]:
    report = ET.parse(REPORT.parent.parent / f"jacoco-{shard}" / REPORT.name).getroot()
    if report.find("sessioninfo") is None:
        raise SystemExit(f"{shard}: JaCoCo report contains no execution sessions")
    groups = scopes(report, modules)
    metrics = []
    for kind in ("LINE", "BRANCH"):
        covered, total = measure(report, groups, kind)
        metrics.append(f"{covered}/{total} ({100 * covered / total:.2f}%)" if total else "0/0")
    rows.append(f"| {shard} | {metrics[0]} | {metrics[1]} |")

summary = "\n".join(rows) + "\n"
print(summary, end="")
if summary_file := os.environ.get("GITHUB_STEP_SUMMARY"):
    with Path(summary_file).open("a", encoding="utf-8") as file:
        file.write(summary + "\n")
PY
}

case ${1:-} in
    test)
        [[ $# -ge 2 ]] || usage
        shift
        test_shard "$@"
        ;;
    aggregate)
        [[ $# -eq 1 ]] || usage
        coverage_report compile 'target/jacoco-*.exec'
        ;;
    summary)
        [[ $# -ge 2 ]] || usage
        shift
        coverage_summary "$@"
        ;;
    *) usage ;;
esac
