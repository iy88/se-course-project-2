#!/usr/bin/env python3
"""Require successful Failsafe reports for the required integration probes."""

from pathlib import Path
from xml.etree import ElementTree

BACKEND = Path(__file__).resolve().parents[1] / "backend"
SUITES = {
    "backend-app": (
        "io.github.iy88.project2.statistics.StatisticsMaterialOpenRabbitIT",
        "io.github.iy88.project2.statistics.messaging.QuestionActivityMessagingIT",
    ),
    "adapter-elasticsearch": ("io.github.iy88.project2.search.ElasticsearchIndexIT",),
    "maintenance": ("io.github.iy88.project2.maintenance.search.ElasticsearchResetIT",),
}


def check_reports(backend: Path) -> None:
    for module, suites in SUITES.items():
        for suite in suites:
            report = backend / module / "target" / "failsafe-reports" / f"TEST-{suite}.xml"
            result = ElementTree.parse(report).getroot()
            tests = int(result.get("tests", "0"))
            expected = {"name": suite, "failures": "0", "errors": "0", "skipped": "0"}
            if result.tag != "testsuite" or tests < 1 or any(result.get(key) != value for key, value in expected.items()):
                raise ValueError(f"{suite} must report passed tests and zero failures, errors or skips")
            print(f"{suite}: {tests} passed")


if __name__ == "__main__":
    try:
        check_reports(BACKEND)
    except (OSError, ElementTree.ParseError, ValueError) as error:
        raise SystemExit(str(error)) from error
