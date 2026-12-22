#!/usr/bin/env python3
"""Load the backend Maven test inventory and check it against the reactor.

Historical class times and counts come from GitHub Actions run 51073487302,
attempt 2. An all-skipped suite's elapsed time describes its skipped execution.
The dependency column lists what a suite uses when enabled, including opt-in
services that are not provisioned by CI.
"""

import argparse
import csv
import re
from pathlib import Path
from xml.etree import ElementTree

QUALITY = Path(__file__).resolve().parent
BACKEND = QUALITY.parent / "backend"
INVENTORY = QUALITY / "backend_shards.tsv"
FIELDS = (
    "module", "engine", "fqcn", "shard", "dependencies",
    "elapsed_seconds", "historical_tests", "historical_skipped",
)
ENGINES = {
    "surefire": re.compile(r"Test.*|.*(?:Test|Tests|TestCase)"),
    "failsafe": re.compile(r"IT.*|.*(?:IT|ITCase)"),
}
PACKAGE = re.compile(r"^package\s+([\w.]+)\s*;", re.MULTILINE)
# Project Java top-level declarations start in column one. JUnit discovers
# nested classes through their enclosing suite; Maven selectors name the outer class.
DECLARATION = re.compile(
    r"^((?:(?:public|abstract|final|sealed|non-sealed|strictfp)\s+)*)"
    r"(?:class|record)\s+(\w+)\b",
    re.MULTILINE,
)
TEST_ANNOTATION = re.compile(r"@(?:Test|ParameterizedTest|RepeatedTest|TestFactory|TestTemplate|Nested)\b")
DEPENDENCIES = {"postgres", "redis", "rabbitmq", "elasticsearch", "oss", "smtp", "mail-inbox", "dashscope"}


def reactor_modules(backend: Path) -> list[str]:
    pom = ElementTree.parse(backend / "pom.xml")
    return [module.text.strip() for module in pom.findall("./{*}modules/{*}module")]


def discover_classes(backend: Path, modules: list[str]) -> dict[tuple[str, str], str]:
    """Return (module, FQCN) keys and their default Maven test engine."""
    classes = {}
    for module in modules:
        for source in sorted((backend / module / "src/test/java").rglob("*.java")):
            content = source.read_text(encoding="utf-8")
            declarations = list(DECLARATION.finditer(content))
            for index, declaration in enumerate(declarations):
                modifiers, name = declaration.groups()
                end = declarations[index + 1].start() if index + 1 < len(declarations) else len(content)
                if name != source.stem and not TEST_ANNOTATION.search(content, declaration.end(), end):
                    continue
                if "abstract" in modifiers.split():
                    continue
                engines = [engine for engine, pattern in ENGINES.items() if pattern.fullmatch(name)]
                if not engines:
                    continue
                package = PACKAGE.search(content)
                if package is None:
                    raise ValueError(f"{source}: Maven test class {name} requires a package")
                key = module, f"{package[1]}.{name}"
                if key in classes or len(engines) > 1:
                    raise ValueError(f"{source}: ambiguous Maven test class {name}")
                classes[key] = engines[0]
    return classes


def validate_metadata(row: dict[str, str], location: str) -> None:
    dependencies = row["dependencies"]
    if dependencies != "-" and set(dependencies.split(",")) - DEPENDENCIES:
        raise ValueError(f"{location}: unknown dependencies {dependencies}")
    elapsed, tests, skipped = (row[field] for field in FIELDS[-3:])
    if (elapsed, tests, skipped) == ("-", "-", "-"):
        return
    if (
        not re.fullmatch(r"\d+(?:\.\d+)?", elapsed)
        or not tests.isdecimal()
        or not skipped.isdecimal()
        or not 0 <= int(skipped) <= int(tests)
    ):
        raise ValueError(f"{location}: invalid historical elapsed time or test counts")


def load_shards(
    inventory: Path = INVENTORY, backend: Path = BACKEND
) -> dict[str, dict[str, list[str]]]:
    """Return Maven selectors grouped by shard and module in reactor order."""
    modules = reactor_modules(backend)
    expected = discover_classes(backend, modules)
    shards = {}
    seen = set()
    with inventory.open(encoding="utf-8", newline="") as stream:
        reader = csv.DictReader(stream, delimiter="\t", strict=True)
        if tuple(reader.fieldnames or ()) != FIELDS:
            raise ValueError(f"{inventory}: invalid TSV header")
        for row in reader:
            location = f"{inventory}:{reader.line_num}"
            if None in row or any(not value for value in row.values()):
                raise ValueError(f"{location}: expected {len(FIELDS)} populated columns")
            module, engine, fqcn, shard = (row[field] for field in FIELDS[:4])
            key = module, fqcn
            if key in seen:
                raise ValueError(f"{location}: duplicate mapping for {module} {fqcn}")
            if key not in expected:
                raise ValueError(f"{location}: no current Maven test class {module} {fqcn}")
            if engine != expected[key]:
                raise ValueError(f"{location}: {fqcn} belongs to {expected[key]}")
            if not (shard == "unit" if engine == "surefire" else re.fullmatch(r"it-[a-z0-9-]+", shard)):
                raise ValueError(f"{location}: invalid shard {shard} for {engine}")
            validate_metadata(row, location)
            seen.add(key)
            shards.setdefault(shard, {}).setdefault(module, []).append(fqcn)

    if missing := expected.keys() - seen:
        selectors = ", ".join(f"{module} {fqcn}" for module, fqcn in sorted(missing))
        raise ValueError(f"{inventory}: missing Maven test classes: {selectors}")
    return {
        shard: {module: assignments[module] for module in modules if module in assignments}
        for shard, assignments in shards.items()
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("shard", help="shard name")
    parser.add_argument("--modules", action="store_true", help="print module paths instead of class selectors")
    args = parser.parse_args()
    try:
        shards = load_shards()
        if args.shard not in shards:
            raise ValueError(f"Unknown shard {args.shard!r}. Available shards: {', '.join(sorted(shards))}")
        modules = shards[args.shard]
        print(",".join(modules if args.modules else (fqcn for classes in modules.values() for fqcn in classes)))
    except (OSError, ElementTree.ParseError, ValueError, csv.Error) as error:
        parser.exit(1, f"{error}\n")


if __name__ == "__main__":
    main()
