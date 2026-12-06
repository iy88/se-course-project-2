"""Enforce the line and branch thresholds on a fresh JaCoCo reactor report."""

import os
from pathlib import Path
import sys
import xml.etree.ElementTree as ET

BACKEND = Path(__file__).resolve().parents[1] / "backend"
REPORT = BACKEND / "coverage-report/target/site/jacoco-aggregate/jacoco.xml"
EXCLUDED = {"maintenance", "coverage-report"}
THRESHOLDS = {"LINE": 85, "BRANCH": 65}


def scopes(root, covered_modules):
    if root.tag != "report":
        raise ValueError("Expected a JaCoCo report")
    groups = root.findall("group")
    names = [group.attrib["name"] for group in groups]
    if len(names) != len(set(names)) or set(names) != covered_modules:
        raise ValueError(f"Expected coverage groups {sorted(covered_modules)}, found {sorted(names)}")
    return groups


def counts(element, kind, required):
    counters = element.findall(f"counter[@type='{kind}']")
    if not counters and not required:
        return 0, 0
    if len(counters) != 1:
        raise ValueError(f"{element.attrib.get('name', element.tag)}: invalid {kind} counters")
    covered = int(counters[0].attrib["covered"])
    missed = int(counters[0].attrib["missed"])
    if min(covered, missed) < 0:
        raise ValueError(f"{element.attrib.get('name', element.tag)}: negative {kind} count")
    return covered, missed


def measure(report, groups, kind):
    covered = missed = 0
    for group in groups:
        populated = any(
            int(line.attrib[hit]) + int(line.attrib[miss]) > 0
            for line in group.findall(".//line")
            for hit, miss in ([("ci", "mi")] if kind == "LINE" else [("cb", "mb")])
        )
        hits, misses = counts(group, kind, populated)
        covered += hits
        missed += misses
    if counts(report, kind, required=(covered + missed > 0)) != (covered, missed):
        raise ValueError(f"Aggregate {kind} counts disagree with module counts")
    return covered, covered + missed


def passes(covered, total, minimum):
    return total > 0 and covered * 100 >= total * minimum


def main():
    try:
        pom = ET.parse(BACKEND / "pom.xml")
        modules = {element.text for element in pom.findall("./{*}modules/{*}module")}
        report = ET.parse(REPORT).getroot()
        groups = scopes(report, modules - EXCLUDED)
        results = []
        passed = True
        for kind, minimum in THRESHOLDS.items():
            covered, total = measure(report, groups, kind)
            percent = f"{100 * covered / total:.2f}%" if total else "undefined"
            meets_threshold = passes(covered, total, minimum)
            passed &= meets_threshold
            results.append(
                f"{kind}: {covered}/{total} ({percent}), required ≥ {minimum}% "
                f"— {'PASS' if meets_threshold else 'FAIL'}"
            )
    except (OSError, ET.ParseError, KeyError, ValueError) as error:
        results = [f"JaCoCo coverage failed: {error}"]
        passed = False
    print("\n".join(results))
    if summary := os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(summary).open("a", encoding="utf-8") as file:
            file.write("### JaCoCo coverage\n\n" + "\n".join(f"- {row}" for row in results) + "\n")
    return 0 if passed else 1


if __name__ == "__main__":
    sys.exit(main())
