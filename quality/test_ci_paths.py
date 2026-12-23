import unittest

from ci_paths import changed_areas


ALL = {"backend", "frontend", "user", "admin", "tooling", "metrics"}


class ChangedAreasTest(unittest.TestCase):
    def test_switches_only_the_affected_application(self):
        for app in ("user", "admin"):
            with self.subTest(app=app):
                path = f"frontend/apps/{app}-web/src/routes.ts"
                self.assertEqual(changed_areas([path]), {"frontend", app, "tooling", "metrics"})

    def test_backend_activates_the_whole_reactor(self):
        for path in ("backend/qa/pom.xml", "backend/adapter-redis/src/test/java/RedisIT.java"):
            with self.subTest(path=path):
                self.assertEqual(changed_areas([path]), {"backend", "tooling", "metrics"})

    def test_frontend_reads_backend_contract_fixtures(self):
        for path in (
            "backend/backend-app/src/main/resources/static/openapi.json",
            "backend/backend-app/src/test/resources/contracts/i02-fixtures.json",
            "backend/backend-app/src/test/resources/contracts/examples.openapi.json",
            "backend/maintenance/src/main/resources/demo/covers/course-cover-1.jpg",
        ):
            with self.subTest(path=path):
                self.assertEqual(changed_areas([path]), ALL)

    def test_frontend_contract_tests_read_flyway_migrations(self):
        path = "backend/database-migrations/src/main/resources/db/migration/V10__qa_baseline.sql"
        self.assertEqual(changed_areas([path]), {"backend", "frontend", "tooling", "metrics"})

    def test_frontend_contract_tests_read_design_sources(self):
        for path in (
            "docs/design/implementation-plan/iteration-03/contract-fixtures.json",
            "docs/design/implementation-plan/iteration-03/00-public-contract.md",
            "docs/design/implementation-plan/iteration-03/cross-slice-contracts.md",
            "docs/design/implementation-plan/iteration-03/storage-contract.md",
            "docs/design/test-cases/TASK-001-详细设计验证.md",
            "docs/design/test-cases/LLM额度管理.md",
        ):
            with self.subTest(path=path):
                self.assertEqual(changed_areas([path]), {"frontend", "tooling"})

    def test_shared_frontend_tooling_checks_both_apps(self):
        for path in (
            "frontend/packages/api-client/test/qa-stream.test.mjs",
            "frontend/e2e/support/config.mjs",
            "frontend/pnpm-lock.yaml",
            "frontend/dev-proxy.mjs",
        ):
            with self.subTest(path=path):
                self.assertEqual(changed_areas([path]), {"frontend", "user", "admin", "tooling", "metrics"})

    def test_external_test_inputs_do_not_trigger_source_metrics(self):
        self.assertEqual(changed_areas(["scripts/test-search-rabbit-acceptance.sh"]), {"backend", "tooling"})
        for path in (
            "scripts/dev/tests/dev-proxy.test.mjs",
            "scripts/dev/supervisor.mjs",
            ".node-version",
        ):
            with self.subTest(path=path):
                self.assertEqual(changed_areas([path]), {"frontend", "user", "admin", "tooling"})

    def test_deployment_changes_select_the_job_with_release_tests(self):
        for path in (
            "Jenkinsfile",
            "scripts/deploy/release-contract.json",
            "scripts/deploy/nginx/project2-api-routes.conf",
            "docs/design/运行与部署说明.md",
        ):
            with self.subTest(path=path):
                self.assertEqual(changed_areas([path]), {"tooling"})

    def test_path_classifier_only_runs_tooling_but_other_quality_scripts_still_run_all(self):
        tools = ["Jenkinsfile", "quality/ci_paths.py", "quality/test_ci_paths.py"]
        for path in tools:
            self.assertEqual(changed_areas([path]), {"tooling"})
        self.assertEqual(changed_areas(tools + ["scripts/deploy/install-host.py"]), {"tooling"})
        for path in ("quality/ci_baseline.py", "quality/ci_scope.py", "quality/test_ci.py",
                     "quality/test_ci_baseline.py", "quality/other/ci_paths.py"):
            with self.subTest(path=path):
                self.assertEqual(changed_areas(tools + [path]), ALL)

    def test_jenkins_does_not_mask_changes_to_application_code(self):
        deploy = ["Jenkinsfile", "scripts/deploy/orchestrate.py", "docs/design/decisions/01-index.md"]
        self.assertEqual(changed_areas(deploy), {"tooling"})
        self.assertEqual(changed_areas(deploy + ["backend/qa/pom.xml"]), {"backend", "tooling", "metrics"})
        self.assertEqual(changed_areas(deploy + ["frontend/apps/admin-web/src/main.tsx"]),
                         {"frontend", "admin", "tooling", "metrics"})
        self.assertEqual(changed_areas(deploy + [".github/workflows/ci.yml"]), ALL)

    def test_plain_document_changes_can_skip_the_builds(self):
        for path in ("README.md", "docs/requirements/01-项目概述.md", "quality/README.md"):
            with self.subTest(path=path):
                self.assertEqual(changed_areas([path]), set())
        self.assertEqual(changed_areas([]), set())

    def test_unrecognized_paths_ci_and_quality_code_run_everything(self):
        for path in (
            ".github/workflows/ci.yml", "quality/shard_reports.py", "quality/limits.json",
            "other/Jenkinsfile", "new-component/build.toml", "docs/unknown-data.json", "frontend/../unknown.ts",
        ):
            with self.subTest(path=path):
                self.assertEqual(changed_areas([path]), ALL)

    def test_renamed_and_added_paths_are_combined(self):
        self.assertEqual(changed_areas([
            "frontend/apps/user-web/src/old.ts",
            "frontend/apps/admin-web/src/new.ts",
            "backend/qa/pom.xml",
            "README.md",
        ]), ALL)


if __name__ == "__main__":
    unittest.main()
