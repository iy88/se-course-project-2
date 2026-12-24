#!/usr/bin/env python3
"""Collect and reconcile Maven test reports for the backend CI shards."""

import argparse
from collections import Counter
from dataclasses import dataclass
from hashlib import sha256
import json
import math
import os
from pathlib import Path
import re
from shutil import copyfileobj
from xml.etree import ElementTree as ET

BACKEND = Path(__file__).resolve().parents[1] / "backend"
MANIFEST = "manifest.json"
SUMMARY = "summary.md"
REPORT_DIRS = ("surefire-reports", "failsafe-reports")
COUNTERS = {"failure": "failures", "error": "errors", "skipped": "skipped"}

# The former full CI run (51073487302) intentionally lacks live service credentials
# and some local fixtures. Each exception covers exactly one fully skipped suite.
KNOWN_SKIPS = {
    ("backend-app", "AcceptanceEnvironmentProbeTest"): 1,
    ("backend-app", "SearchRabbitDeliveryIT"): 1,
    ("backend-app", "account.maintenance.IdentityChangeHandoffIT"): 1,
    ("backend-app", "account.profile.AccountAvatarLiveIT"): 1,
    ("backend-app", "account.profile.AccountAvatarRabbitIT"): 1,
    ("backend-app", "account.verification.AccountMailDeliveryIT"): 4,
    ("backend-app", "account.verification.AccountVerificationRabbitIT"): 1,
    ("backend-app", "material.messaging.MaterialOutboxRabbitIT"): 1,
    ("backend-app", "notification.runtime.NotificationRabbitDeliveryIT"): 3,
    ("backend-app", "qa.attachment.QaAttachmentOssIT"): 1,
    ("backend-app", "qa.bridge.DashScopeLiveIT"): 5,
    ("backend-app", "qa.messaging.GenerationRabbitDeliveryIT"): 1,
    # Requires explicit it.recoveryLive and an isolated PostgreSQL, OSS and ES environment.
    ("backend-app", "runtime.ledger.RecoveryLiveIT"): 1,
}
PACKAGE = "io.github.iy88.project2."
CLASS_NAME = re.compile(r"[\w$]+(?:\.[\w$]+)+", re.ASCII)


@dataclass(frozen=True)
class Suite:
    module: str
    name: str
    tests: int
    failures: int
    errors: int
    skipped: int
    seconds: float

    @property
    def owner(self):
        return self.name.split("$", 1)[0]


def regular_file(path):
    if path.is_symlink() or not path.is_file():
        raise ValueError(f"missing regular file: {path}")
    return path


def digest(path):
    with regular_file(path).open("rb") as stream:
        checksum = sha256()
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            checksum.update(block)
    return checksum.hexdigest()


def copy_new(source, destination):
    destination.parent.mkdir(parents=True, exist_ok=True)
    with regular_file(source).open("rb") as data, destination.open("xb") as output:
        try:
            copyfileobj(data, output)
        except OSError:
            destination.unlink()
            raise


def exec_header(path):
    with regular_file(path).open("rb") as stream:
        # JaCoCo's header flag and magic number, followed by version and records.
        if stream.read(3) != b"\x01\xc0\xc0" or len(stream.read(3)) != 3:
            raise ValueError(f"missing or invalid JaCoCo data: {path}")


def reports_for(shard):
    return REPORT_DIRS[0 if shard == "unit" else 1]


def read_suite(path, module):
    root = ET.parse(regular_file(path)).getroot()
    name = root.get("name", "")
    if root.tag != "testsuite" or not CLASS_NAME.fullmatch(name) or path.name != f"TEST-{name}.xml":
        raise ValueError("XML suite name must match the report filename")
    counts = {key: int(root.attrib[key]) for key in ("tests", *COUNTERS.values())}
    seconds = float(root.attrib["time"])
    if not math.isfinite(seconds) or seconds < 0:
        raise ValueError("invalid test duration")
    cases = set()
    results = Counter()
    sanitized = ET.Element("testsuite", {"name": name, "time": str(seconds)})
    sanitized.attrib.update({key: str(value) for key, value in counts.items()})
    for case in root.findall("testcase"):
        class_name = case.attrib["classname"]
        test_name = case.attrib["name"]
        identity = class_name, test_name
        if (not test_name.strip() or not CLASS_NAME.fullmatch(class_name)
                or class_name.split("$", 1)[0] != name.split("$", 1)[0]):
            raise ValueError("invalid test case identity")
        if identity in cases:
            raise ValueError(f"duplicate test case in {class_name}")
        cases.add(identity)
        clean_case = ET.SubElement(sanitized, "testcase", {"name": test_name, "classname": class_name})
        if "time" in case.attrib:
            duration = float(case.attrib["time"])
            if not math.isfinite(duration) or duration < 0:
                raise ValueError("invalid test case duration")
            clean_case.set("time", str(duration))
        outcomes = [item.tag for item in case if item.tag not in ("system-out", "system-err")]
        if len(outcomes) > 1 or any(outcome not in COUNTERS for outcome in outcomes):
            raise ValueError("invalid, flaky or retried test result")
        for outcome in outcomes:
            results[COUNTERS[outcome]] += 1
            ET.SubElement(clean_case, outcome)
    actual = {key: results[key] for key in COUNTERS.values()}
    if counts != {"tests": len(cases), **actual}:
        raise ValueError("test counts must match the list of cases")
    return Suite(module, name, seconds=seconds, **counts), cases, sanitized


def reconcile(shard, expected, suites):
    errors = []
    missing = {(module, name) for module, names in expected.items() for name in names}
    for suite in suites:
        label = f"{shard}/{suite.module}/{suite.name}"
        if suite.tests:
            missing.discard((suite.module, suite.owner))
        if suite.owner not in expected[suite.module]:
            errors.append(f"{label}: suite is not assigned to this shard")
        if suite.failures or suite.errors:
            errors.append(f"{label}: {suite.failures} failures, {suite.errors} errors")
        allowed = KNOWN_SKIPS.get((suite.module, suite.name.removeprefix(PACKAGE)), 0)
        if suite.skipped and (not suite.name.startswith(PACKAGE) or suite.skipped != allowed
                              or suite.tests != allowed):
            errors.append(f"{label}: unexpected skips ({suite.skipped} of {suite.tests} tests)")
    errors.extend(f"{shard}/{module}: missing suite {name}" for module, name in sorted(missing))
    return errors


def summary(label, suites, errors):
    tests = sum(suite.tests for suite in suites)
    failures = sum(suite.failures for suite in suites)
    runtime_errors = sum(suite.errors for suite in suites)
    skipped = sum(suite.skipped for suite in suites)
    duration = sum(suite.seconds for suite in suites)
    lines = [
        f"### {label}",
        "",
        f"{len(suites)} suites, {tests} tests, {failures} failures, "
        f"{runtime_errors} errors, {skipped} skipped, {duration:.3f} s summed suite time.",
    ]
    if errors:
        lines.extend(("", "Report validation failed", "", *[f"- {error}" for error in errors]))
    waived = [suite for suite in suites if suite.skipped]
    if waived:
        lines.extend(("", "Skipped tests by suite", ""))
        lines.extend(f"- {suite.skipped} · `{suite.module}/{suite.name}`" for suite in waived)
    if suites:
        lines.extend(("", "Slowest 10 suites by elapsed time", ""))
        slowest = sorted(suites, key=lambda suite: (-suite.seconds, suite.module, suite.name))[:10]
        lines.extend(f"- {suite.seconds:.3f} s · `{suite.module}/{suite.name}`" for suite in slowest)
    return "\n".join(lines) + "\n"


def publish_summary(report):
    print(report, end="")
    if path := os.getenv("GITHUB_STEP_SUMMARY"):
        with Path(path).open("a", encoding="utf-8") as stream:
            stream.write(report + "\n")


def collect(backend, shard, expected, directory, commit):
    directory.mkdir(parents=True, exist_ok=True)
    manifest = {"shard": shard, "sha": commit, "files": {}}
    suites, errors = [], []
    for report_dir in REPORT_DIRS:
        for path in sorted(backend.glob(f"*/target/{report_dir}/TEST-*.xml")):
            if path.parts[-4] not in expected or report_dir != reports_for(shard):
                errors.append(f"{shard}: unexpected test report {path.relative_to(backend)}")
    for module in sorted(expected):
        target = Path(module, "target")
        exec_file = target / "jacoco.exec"
        try:
            exec_header(backend / exec_file)
            copy_new(backend / exec_file, directory / exec_file)
            manifest["files"][exec_file.as_posix()] = digest(directory / exec_file)
        except (OSError, ValueError) as error:
            errors.append(f"{shard}/{module}: {error}")

        report_dir = target / reports_for(shard)
        for source in sorted((backend / report_dir).glob("TEST-*.xml")):
            relative = report_dir / source.name
            try:
                suite, _, sanitized = read_suite(source, module)
                suites.append(suite)
                destination = directory / relative
                destination.parent.mkdir(parents=True, exist_ok=True)
                # Build properties, captured streams, and failure messages may contain secrets.
                with destination.open("xb") as output:
                    ET.ElementTree(sanitized).write(output, encoding="utf-8", xml_declaration=True)
                manifest["files"][relative.as_posix()] = digest(destination)
            except (OSError, ValueError, KeyError, ET.ParseError) as error:
                errors.append(f"{shard}/{relative}: {error}")

    errors.extend(reconcile(shard, expected, suites))
    manifest["complete"] = not errors
    report = summary(f"Backend {shard}", suites, errors)
    publish_summary(report)
    with (directory / SUMMARY).open("x", encoding="utf-8") as stream:
        stream.write(report)
    with (directory / MANIFEST).open("x", encoding="utf-8") as stream:
        json.dump(manifest, stream, indent=2, sort_keys=True)
        stream.write("\n")
    return errors


def archive_files(directory):
    if directory.is_symlink() or not directory.is_dir():
        raise ValueError(f"missing shard directory: {directory}")
    files = set()
    for path in directory.rglob("*"):
        if path.is_dir() and not path.is_symlink():
            continue
        regular_file(path)
        files.add(path.relative_to(directory).as_posix())
    return files


def unique_keys(pairs):
    value = {}
    for key, entry in pairs:
        if key in value:
            raise ValueError(f"duplicate manifest key: {key}")
        value[key] = entry
    return value


def validated_shard(directory, shard, expected, commit):
    actual = archive_files(directory)
    if not {MANIFEST, SUMMARY} <= actual:
        raise ValueError(f"missing manifest or summary: {directory}")
    manifest = json.loads((directory / MANIFEST).read_text(encoding="utf-8"), object_pairs_hook=unique_keys)
    if not isinstance(manifest, dict) or manifest.get("shard") != shard or manifest.get("sha") != commit:
        raise ValueError("manifest shard or commit does not match this build")
    files = manifest.get("files")
    if not isinstance(files, dict) or set(files) != actual - {MANIFEST, SUMMARY, "maven.log"}:
        raise ValueError("manifest and archive file lists differ")
    needed_exec = {Path(module, "target", "jacoco.exec") for module in expected}
    plan, suites, identities = {}, [], set()
    for entry, expected_digest in sorted(files.items()):
        relative = Path(entry)
        source = directory / relative
        parts = relative.parts
        is_exec = relative in needed_exec
        is_report = (
            len(parts) == 4 and parts[0] in expected
            and parts[1:3] == ("target", reports_for(shard))
            and parts[3].startswith("TEST-") and parts[3].endswith(".xml")
            and CLASS_NAME.fullmatch(parts[3][5:-4])
        )
        if not is_exec and not is_report:
            raise ValueError(f"unexpected shard file: {entry}")
        if digest(source) != expected_digest:
            raise ValueError(f"SHA-256 mismatch: {entry}")
        if is_exec:
            exec_header(source)
            plan[source] = relative.with_name(f"jacoco-{shard}.exec")
            needed_exec.remove(relative)
            continue

        suite, cases, _ = read_suite(source, parts[0])
        cases = {(parts[0], reports_for(shard), *case) for case in cases}
        if identities & cases:
            raise ValueError(f"duplicate test identity: {entry}")
        identities.update(cases)
        suites.append(suite)
        plan[source] = relative

    errors = reconcile(shard, expected, suites)
    errors.extend(f"missing JaCoCo data: {path}" for path in sorted(needed_exec))
    if manifest.get("complete") is not True:
        errors.append("shard collection reported errors")
    return plan, suites, identities, errors


def restore(backend, shards, directory, commit):
    if directory.is_symlink() or not directory.is_dir():
        raise ValueError(f"missing shard root: {directory}")
    unexpected = {path.name for path in directory.iterdir()} - shards.keys()
    if unexpected:
        raise ValueError(f"unexpected shard directories or files: {', '.join(sorted(unexpected))}")
    plan, suites, errors, identities = {}, [], [], set()
    for shard, expected in sorted(shards.items()):
        try:
            batch, batch_suites, batch_identities, batch_errors = validated_shard(
                directory / shard, shard, expected, commit
            )
            suites.extend(batch_suites)
            errors.extend(batch_errors)
            if set(batch.values()) & plan.keys() or batch_identities & identities:
                raise ValueError("duplicate reports or test identities across shards")
            plan.update({destination: source for source, destination in batch.items()})
            identities.update(batch_identities)
        except (OSError, ValueError, KeyError, ET.ParseError) as error:
            errors.append(f"{shard}: {error}")

    existing = set(backend.glob("*/target/*.exec"))
    for report_dir in REPORT_DIRS:
        existing.update(backend.glob(f"*/target/{report_dir}/TEST-*.xml"))
    errors.extend(f"existing report or JaCoCo data: {path}" for path in sorted(existing))
    for destination in plan:
        if any((backend / parent).is_symlink() for parent in destination.parents):
            errors.append(f"symlink in restore destination: {destination}")
    publish_summary(summary("Backend total", suites, errors))
    if errors:
        return errors
    restored = []
    try:
        for destination, source in plan.items():
            copy_new(source, backend / destination)
            restored.append(backend / destination)
    except OSError:
        for path in restored:
            path.unlink()
        raise
    return errors


def main():
    from backend_shards import load_shards

    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    collect_command = commands.add_parser("collect")
    collect_command.add_argument("shard")
    collect_command.add_argument("directory", type=Path)
    restore_command = commands.add_parser("restore")
    restore_command.add_argument("directory", type=Path)
    args = parser.parse_args()
    commit = os.getenv("GITHUB_SHA", "")
    if not re.fullmatch(r"[a-f0-9]{40}", commit):
        parser.error("GITHUB_SHA must contain the 40-character checkout commit")
    try:
        shards = load_shards()
        if args.command == "collect":
            errors = collect(BACKEND, args.shard, shards[args.shard], args.directory, commit)
        else:
            errors = restore(BACKEND, shards, args.directory, commit)
        return bool(errors)
    except (OSError, ValueError, KeyError) as error:
        raise SystemExit(str(error)) from error


if __name__ == "__main__":
    raise SystemExit(main())
