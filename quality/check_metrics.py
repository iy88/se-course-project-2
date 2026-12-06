"""Measure Java and TypeScript source using their Tree-sitter grammars."""

from dataclasses import dataclass
import json
from math import ceil
import os
from pathlib import Path
import re
import statistics
import sys

from tree_sitter import Language, Parser
import tree_sitter_java
import tree_sitter_typescript

ROOT = Path(__file__).resolve().parents[1]
PARSERS = {
    ".java": Parser(Language(tree_sitter_java.language())),
    ".tsx": Parser(Language(tree_sitter_typescript.language_tsx())),
}
for suffix in (".ts", ".js", ".mjs", ".jsx"):
    grammar = tree_sitter_typescript.language_tsx if suffix == ".jsx" else (
        tree_sitter_typescript.language_typescript
    )
    PARSERS[suffix] = Parser(Language(grammar()))

COMMENTS = {"comment", "line_comment", "block_comment", "hash_bang_line"}
FUNCTIONS = {
    "method_declaration", "constructor_declaration", "compact_constructor_declaration",
    "lambda_expression", "function_declaration", "function_expression", "arrow_function",
    "method_definition", "generator_function", "generator_function_declaration",
}
CONTROL = {
    "if_statement", "for_statement", "enhanced_for_statement", "for_in_statement",
    "while_statement", "do_statement", "switch_statement", "switch_expression",
    "catch_clause", "ternary_expression",
}
SWITCH_CASES = {"switch_label", "switch_case"}
LOGICAL = {"&&", "||", "??", "&&=", "||=", "??="}


def walk(node):
    yield node
    for child in node.children:
        yield from walk(child)


def sloc(node):
    rows = set()
    for token in walk(node):
        if token.child_count or token.type in COMMENTS or not token.text:
            continue
        for offset, line in enumerate(token.text.splitlines()):
            if line.strip():
                rows.add(token.start_point.row + offset)
    return len(rows)


def is_else_if(node):
    parent = node.parent
    return node.type == "if_statement" and (
        parent.type == "else_clause" or (
            parent.type == "if_statement" and parent.child_by_field_name("alternative") == node
        )
    )


@dataclass
class Complexity:
    cyclomatic: int = 1
    cognitive: int = 0
    nesting: int = 0

    def visit(self, node, depth=0):
        if node.type in FUNCTIONS:
            return
        operator = node.child_by_field_name("operator")
        if operator and operator.type in LOGICAL:
            self.cyclomatic += 1
            parent_operator = node.parent.child_by_field_name("operator")
            if not parent_operator or parent_operator.type != operator.type:
                self.cognitive += 1
        if node.type == "else":
            if not node.next_named_sibling or node.next_named_sibling.type != "if_statement":
                self.cognitive += 1
        if node.type in SWITCH_CASES and any(child.type == "case" for child in node.children):
            self.cyclomatic += 1

        control = node.type in CONTROL
        # The parent if already accounts for the nesting level of an else-if chain.
        nested = depth - int(is_else_if(node))
        if control:
            self.cognitive += 1 + (0 if is_else_if(node) else nested)
            if node.type not in {"switch_statement", "switch_expression"}:
                self.cyclomatic += 1
            self.nesting = max(self.nesting, nested + 1)
        for child in node.children:
            self.visit(child, nested + int(control))


def measurements(path, root, limits, side):
    if re.search(limits["tests"], path):
        file_limit = limits["test_sloc"]
    else:
        caps = [limits["production_sloc"]]
        for category in limits["categories"][side]:
            if re.search(category["pattern"], path) and (
                "except" not in category or not re.search(category["except"], path)
            ):
                caps.append(category["sloc"])
        if side == "backend" and any(node.type == "record_declaration" for node in root.children):
            caps.append(250)
        file_limit = min(caps)
    yield 1, "file sloc", sloc(root), file_limit
    for node in walk(root):
        if node.type not in FUNCTIONS:
            continue
        body = node.child_by_field_name("body")
        if not body:
            continue
        complexity = Complexity()
        complexity.visit(body)
        values = {"sloc": sloc(node), **vars(complexity)}
        for metric, ceiling in limits["function"].items():
            yield node.start_point.row + 1, f"function {metric}", values[metric], ceiling


def source_paths(patterns, excludes):
    paths = {path for pattern in patterns for path in ROOT.glob(pattern)}
    for path in sorted(paths):
        name = path.relative_to(ROOT).as_posix()
        if path.suffix in PARSERS and path.is_file() and name not in excludes:
            yield name, path


def check_side(side, limits):
    issues = []
    sizes = []
    exceptions = limits["exceptions"]
    paths = list(source_paths(limits["sources"][side], limits["exclude"]))
    if not paths:
        raise ValueError(f"{side}: no matching source files")
    for name, path in paths:
        root = PARSERS[path.suffix].parse(path.read_bytes()).root_node
        if root.has_error:
            broken = next(node for node in walk(root) if node.is_error or node.is_missing)
            issues.append(f"{name}:{broken.start_point.row + 1}: syntax cannot be parsed")
            continue
        checks = list(measurements(name, root, limits, side))
        if not re.search(limits["tests"], name):
            sizes.append(checks[0][2])
        for row, metric, value, ceiling in checks:
            exception = exceptions.get(name, {}).get(metric)
            if exception:
                ceiling = exception["ceiling"]
            if value > ceiling:
                issues.append(f"{name}:{row}: {metric} {value} exceeds {ceiling}")
    return sizes, issues


def stats(side, values):
    ordered = sorted(values)
    p90 = ordered[ceil(len(ordered) * 0.90) - 1]
    p95 = ordered[ceil(len(ordered) * 0.95) - 1]
    large = sum(value > 400 for value in ordered) / len(ordered)
    return f"{side}: median {statistics.median(ordered)}, P90 {p90}, P95 {p95}, >400 SLOC {large:.1%}"


def main():
    limits = json.loads((ROOT / "quality/limits.json").read_text(encoding="utf-8"))
    for path, metrics in limits["exceptions"].items():
        for metric, entry in metrics.items():
            if not (ROOT / path).is_file() or not all(
                entry.get(key) for key in ("ceiling", "reason", "owner", "cr")
            ) or not entry["cr"].startswith("https://"):
                raise ValueError(f"Incomplete exception for {path}: {metric}")
    summary = []
    issues = []
    for side in limits["sources"]:
        sizes, violations = check_side(side, limits)
        issues.extend(violations)
        summary.append(stats(side, sizes) if sizes else f"{side}: no valid production sources")
    print("\n".join(summary + issues))
    if output := os.environ.get("GITHUB_STEP_SUMMARY"):
        with Path(output).open("a", encoding="utf-8") as file:
            file.write("### Source metrics\n\n" + "\n".join(f"- {row}" for row in summary + issues) + "\n")
    return int(bool(issues))


if __name__ == "__main__":
    sys.exit(main())
