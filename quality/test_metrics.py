import unittest

from check_metrics import Complexity, PARSERS, measurements, sloc, walk


class MetricsTest(unittest.TestCase):
    def test_java_counts_code_lines_and_ignores_comments(self):
        root = PARSERS[".java"].parse(b"""
            class Fixture {
                // standalone comment
                int answer() { /* not a separate line */
                    var text = "// inside a string";
                    return text.length()
                        + 1;
                }
            }
        """).root_node
        self.assertFalse(root.has_error)
        self.assertEqual(sloc(root), 7)

    def test_typescript_counts_nested_control_and_logical_sequences(self):
        root = PARSERS[".ts"].parse(b"""
            function choose(ok: boolean, ready: boolean, enabled: boolean) {
                if (ok && ready && enabled) {
                    while (ok) {
                        return ready ? 1 : 2;
                    }
                } else if (ready || enabled) {
                    return 3;
                }
                return 4;
            }
        """).root_node
        self.assertFalse(root.has_error)
        complexity = Complexity()
        complexity.visit(root.children[0].child_by_field_name("body"))
        self.assertEqual(vars(complexity), {"cyclomatic": 8, "cognitive": 9, "nesting": 3})

    def test_lambda_is_checked_separately_and_reports_an_overage(self):
        root = PARSERS[".java"].parse(b"""
            class Fixture {
                Runnable action() {
                    return () -> {
                        if (ready()) {
                            while (ready()) {
                                if (ready()) {
                                    break;
                                }
                            }
                        }
                    };
                }
            }
        """).root_node
        self.assertFalse(root.has_error)
        limits = {
            "tests": r"/test/", "test_sloc": 1000, "production_sloc": 800,
            "categories": {"backend": []},
            "function": {"sloc": 100, "cyclomatic": 3, "cognitive": 25, "nesting": 2},
        }
        checks = list(measurements("backend/Fixture.java", root, limits, "backend"))
        overages = [(row, metric, count) for row, metric, count, limit in checks if count > limit]
        self.assertEqual(overages, [(4, "function cyclomatic", 4), (4, "function nesting", 3)])
        self.assertEqual(sum(node.type == "lambda_expression" for node in walk(root)), 1)
