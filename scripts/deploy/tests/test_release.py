import contextlib
import fcntl
import importlib.util
import io
import json
from pathlib import Path
import tarfile
import tempfile
import unittest
from unittest.mock import patch
import zipfile

DEPLOY = Path(__file__).resolve().parents[1]
SHA = "a" * 40
DIGEST = "b" * 64
OLD_SHA = "c" * 40
OLD_DIGEST = "d" * 64
OLD_NAME = f"{OLD_SHA}-{OLD_DIGEST[:16]}"
CANDIDATE_NAME = f"{SHA}-{DIGEST[:16]}"
UPLOAD = Path("/srv/project2/incoming/release.abcdefgh")
DEFAULT_MIGRATIONS = {
    "V1__init.sql": b"select 1;\n",
    "V2__next.sql": b"select 2;\n",
}
SEMANTIC_WORK = ("project2.event.semantic", *(f"project2.task.semantic.{i}" for i in range(4)))
SEMANTIC_DEAD = "project2.dead.semantic"
DEFAULT_CONTRACT = {
    "mqProtocolVersion": 1,
    "requiredQueues": [
        "project2.task.runtime.recover",
        "project2.task.statistics.material-open",
    ],
    "drainQueues": [
        "project2.task.runtime.recover",
        "project2.task.statistics.material-open",
    ],
}


def load(name):
    spec = importlib.util.spec_from_file_location(name, DEPLOY / f"{name}.py")
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


release = load("activate-release")
policy = load("orchestrate")


def make_release(root, release_id, migrations=None, contract=DEFAULT_CONTRACT):
    work = root / "releases" / release_id
    backend = work / "backend"
    backend.mkdir(parents=True)
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as nested:
        for name, content in (migrations or DEFAULT_MIGRATIONS).items():
            nested.writestr(f"db/migration/{name}", content)
    with zipfile.ZipFile(backend / "maintenance.jar", "w") as jar:
        jar.writestr("BOOT-INF/lib/database-migrations-0.0.1-SNAPSHOT.jar", buffer.getvalue())
        jar.writestr("BOOT-INF/lib/postgresql-42.7.0.jar", b"pg")
        jar.writestr("BOOT-INF/lib/amqp-client-5.21.0.jar", b"amqp")
        jar.writestr("BOOT-INF/lib/slf4j-api-2.0.0.jar", b"slf4j")
    if contract is not None:
        (backend / "release-contract.json").write_text(json.dumps(contract))
    return work


def write_config(root, api_count=2, worker_count=2, **override):
    settings = {
        "APP_ENV": "prod",
        "DASHSCOPE_GENERAL_MODEL": "general", "DASHSCOPE_RERANKER_MODEL": "rank",
        "DASHSCOPE_EMBEDDING_MODEL": "embed",
        "MODEL_TOKENS_PER_MINUTE": 5000000, "MODEL_MAX_INFLIGHT": 16,
        "MODEL_SEND_WINDOW_MS": 5000, "RERANK_SEND_WINDOW_MS": 5000, "EMBEDDING_SEND_WINDOW_MS": 5000,
        "RERANK_REQUESTS_PER_MINUTE": 2400, "RERANK_TOKENS_PER_MINUTE": 7200000, "RERANK_MAX_INFLIGHT": 8,
        "EMBEDDING_REQUESTS_PER_MINUTE": 6000, "EMBEDDING_INPUT_UNITS_PER_MINUTE": 5000000,
        "EMBEDDING_MAX_IN_FLIGHT": 16, "QA_MQ_SHARD_COUNT": 1, "MODEL_MAX_ATTEMPTS": 2,
        "QA_GENERATION_MQ_CONSUMER_CONCURRENCY": 2, "QA_MODEL_GENERATE_MQ_CONSUMER_CONCURRENCY": 8,
        "QA_GENERATION_MQ_CONSUMER_PREFETCH": 1, "QA_SSE_MAX_CONCURRENT_READS": 2,
        "API_DATABASE_POOL_MAX_SIZE": 16, "WORKER_DATABASE_POOL_MAX_SIZE": 22,
        "SCHEDULER_DATABASE_POOL_MAX_SIZE": 8,
        "QUESTION_ACTIVITY_MQ_CONNECTION_TIMEOUT_MS": 3000, "QUESTION_ACTIVITY_MQ_CONSUMER_CONCURRENCY": 1,
        "QUESTION_ACTIVITY_MQ_CONSUMER_PREFETCH": 1, "QA_GENERATION_MQ_CONNECTION_TIMEOUT_MS": 3000,
        "QA_GENERATION_DEADLINE_MS": 180000, "QA_GENERATION_RECOVERY_SCAN_LIMIT": 100,
        "OUTBOX_PUBLISH_BATCH_SIZE": 40, "OUTBOX_PUBLISH_CONFIRM_TIMEOUT_MS": 3000,
        "OUTBOX_RECOVERY_INTERVAL_MS": 3000, "MODEL_QUOTA_GROUP": "prod", "EMBEDDING_QUOTA_GROUP": "prod",
        "APP_LLM_QUOTA_PRICING_VERSION": "test-v1", "MODEL_CONNECT_TIMEOUT_MS": 15000,
        "MODEL_FIRST_RESPONSE_TIMEOUT_MS": 120000, "MODEL_STREAM_IDLE_TIMEOUT_MS": 90000,
        "MODEL_EXECUTION_LEASE_MS": 60000, "MODEL_CALL_TIMEOUT_MS": 60000, "EMBEDDING_CALL_TIMEOUT_MS": 10000,
        "LLM_CONTEXT_LIMIT_TOKENS": 1000000, "LLM_INPUT_LIMIT_TOKENS": 991808,
        "LLM_THINKING_INPUT_LIMIT_TOKENS": 983616, "LLM_MAX_OUTPUT_TOKENS": 131072,
        "QA_PLAN_MAX_SUBQUERIES": 4, "QA_PLAN_MAX_INPUT_TOKENS": 2048,
        "QA_PLAN_MAX_OUTPUT_TOKENS": 256, "QA_PLAN_TIMEOUT_MS": 15000,
        "QA_SSE_HEARTBEAT_SECONDS": 15, "QA_SSE_MAX_PENDING_BYTES": 524288, "QA_SSE_CATCHUP_LIMIT": 100,
        "QA_STREAM_BATCH_MAX_MS": 100, "QA_STREAM_BATCH_MAX_BYTES": 8192, "QA_STREAM_BATCH_MAX_ITEMS": 32,
        "QA_STREAM_EVENT_RETENTION_SECONDS": 86400, "QA_RERANK_MIN_SCORE": "0.60",
        "QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED": "false", "QA_HISTORY_VECTOR_WEIGHT": "0.0",
        "APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT": "150", "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT": "30",
        "APP_LLM_QUOTA_EMBEDDING_INPUT_CREDITS_PER_MILLION_TOKENS": "15.625",
        "APP_LLM_QUOTA_RERANKER_INPUT_CREDITS_PER_MILLION_TOKENS": "62.5",
        "APP_LLM_QUOTA_GENERAL_INPUT_CREDITS_PER_MILLION_TOKENS": "100",
        "APP_LLM_QUOTA_GENERAL_OUTPUT_CREDITS_PER_MILLION_TOKENS": "337.5",
        "APP_LLM_QUOTA_GENERAL_CACHE_HIT_CREDITS_PER_MILLION_TOKENS": "12.5",
    }
    settings.update(override)
    application = [f"{key}={value}" for key, value in settings.items() if value is not None]
    if api_count is not None:
        application.append(f"API_INSTANCE_COUNT={api_count}")
    if worker_count is not None:
        application.append(f"WORKER_INSTANCE_COUNT={worker_count}")
    (root / "application.env").write_text("\n".join(application) + "\n")
    (root / "maintenance.env").write_text("\n".join([
        "APP_ENV=prod",
        "APP_LLM_QUOTA_SEVEN_DAY_LIMIT_CREDIT=150",
        "APP_LLM_QUOTA_FIVE_HOUR_LIMIT_CREDIT=30",
        "APP_LLM_QUOTA_PRICING_VERSION=test-v1",
        "QA_MQ_SHARD_COUNT=1",
        "DATABASE_URL=jdbc:postgresql://db.internal:5432/kejian",
        "DATABASE_USERNAME=app",
        "DATABASE_PASSWORD=secret-value",
        "DATABASE_OWNER_USERNAME=owner",
        "DATABASE_OWNER_PASSWORD=owner-secret",
        "RABBITMQ_HOST=rabbitmq.internal",
        "RABBITMQ_PORT=5672",
        "RABBITMQ_VHOST=/kejian",
        "RABBITMQ_TOPOLOGY_VERSION=topology-1",
        "RABBITMQ_PUBLISHER_USERNAME=publisher",
        "RABBITMQ_PUBLISHER_PASSWORD=pub-secret",
        "RABBITMQ_CONSUMER_USERNAME=consumer",
        "RABBITMQ_CONSUMER_PASSWORD=consumer-secret",
    ]) + "\n")
    (root / "maintenance-nginx.conf").write_text((DEPLOY / "nginx/bootstrap.conf").read_text())
    units = root / "units"
    units.mkdir(exist_ok=True)
    for template in ("project2-api@.service", "project2-worker@.service", "project2-scheduler@.service"):
        (units / template).write_text("[Unit]\n")


def ports_for(api_count, worker_count):
    return {
        "api": tuple(str(release.API_PORT_BASE + index) for index in range(api_count)),
        "worker": tuple(str(release.WORKER_PORT_BASE + index) for index in range(worker_count)),
        "scheduler": (str(release.SCHEDULER_PORT),),
    }


def metadata_for(name, contract, applied, topology, ports):
    return {
        "release": name,
        "schemaVersion": applied[-1][0] if applied else "0",
        "mqProtocolVersion": contract["mqProtocolVersion"],
        "topologyVersion": topology,
        "apiPorts": list(ports["api"]),
        "workerPorts": list(ports["worker"]),
        "schedulerPorts": list(ports["scheduler"]),
        "activatedAt": "2026-01-01T00:00:00Z",
    }


def build_probe(queues, applied, topology="topology-1", non_empty=(), missing=(), failed=False):
    return {
        "initialized": True,
        "applied": [
            {
                "version": version,
                "script": script,
                "checksum": "0",
                "success": not (failed and index == len(applied) - 1),
            }
            for index, (version, script) in enumerate(applied)
        ],
        "gateState": "OPEN",
        "recoveryEpoch": "00000000-0000-0000-0000-000000000000",
        "topologyVersion": topology,
        "mqAccounts": True,
        "queues": {
            name: {"exists": name not in missing, "nonEmpty": name in non_empty}
            for name in queues
        },
    }


class Origin:
    def __init__(self, root, *, initial=False, old_migrations=None, candidate_migrations=None,
                 old_contract=DEFAULT_CONTRACT, contract=DEFAULT_CONTRACT,
                 api_count=2, worker_count=2, with_state=True, topology="topology-1", old_api_ports=None):
        self.root = root
        (root / "releases").mkdir()
        (root / "slots").mkdir()
        write_config(root, api_count, worker_count)
        self.events = []
        self.recovery_before_maintenance = []
        self.desired_ports = ports_for(api_count, worker_count)
        self.topology = topology
        self.non_empty = ()
        self.missing = ()
        self.failed_migration = False
        self.candidate_name = CANDIDATE_NAME
        self.candidate = make_release(root, CANDIDATE_NAME,
                                      candidate_migrations or DEFAULT_MIGRATIONS, contract)
        self.route = root / "active.conf"
        self.recovery = root / "recovery.conf"
        self.previous = root / "previous.conf"
        self.state_path = root / "release-state.json"
        self.old_release = None
        self.old_ports = {"api": (), "worker": (), "scheduler": ()}
        if initial:
            self.old_route_text = (root / "maintenance-nginx.conf").read_text()
            self.route.write_text(self.old_route_text)
            self.applied_default = [
                (item["version"], item["script"])
                for item in release.migration_metadata(self.candidate)
            ]
        else:
            self.old_release = make_release(root, OLD_NAME,
                                           old_migrations or DEFAULT_MIGRATIONS, old_contract)
            self.applied_default = [
                (item["version"], item["script"])
                for item in release.migration_metadata(self.old_release)
            ]
            self.old_ports = dict(self.desired_ports, api=old_api_ports or self.desired_ports["api"])
            with patch.object(release, "ROOT", root):
                self.old_route_text = release.nginx_route(OLD_NAME, self.old_ports)
            for role, ports in self.old_ports.items():
                for port in ports:
                    (root / "slots" / port).symlink_to(self.old_release, target_is_directory=True)
            self.route.write_text(self.old_route_text)
            if with_state:
                old_meta = metadata_for(OLD_NAME, old_contract, self.applied_default,
                                        topology, self.old_ports)
                self.state_path.write_text(json.dumps({
                    "active": old_meta,
                    "releases": {OLD_NAME: old_meta},
                }))

    def active_route_text(self):
        with patch.object(release, "ROOT", self.root):
            return release.nginx_route(self.candidate_name, self.desired_ports)

    def set_candidate_active(self, protocol=1):
        route = self.active_route_text()
        self.route.write_text(route)
        self.previous.write_text(self.old_route_text)
        for role, ports in self.desired_ports.items():
            for port in ports:
                slot = self.root / "slots" / port
                if slot.is_symlink():
                    slot.unlink()
                slot.symlink_to(self.candidate, target_is_directory=True)
        candidate_meta = metadata_for(self.candidate_name,
                                      {"mqProtocolVersion": protocol},
                                      self.applied_default, self.topology, self.desired_ports)
        self.state_path.write_text(json.dumps({
            "active": candidate_meta,
            "releases": {
                OLD_NAME: metadata_for(OLD_NAME, DEFAULT_CONTRACT, self.applied_default,
                                       self.topology, self.old_ports),
                self.candidate_name: candidate_meta,
            },
        }))
        return route


@contextlib.contextmanager
def patched(origin, failure=None, probe_factory=None):
    events = origin.events

    def verify_java():
        if failure == "java":
            raise RuntimeError("java")

    def ensure_port_available(port):
        if failure == "port":
            raise RuntimeError("busy")

    def unit(action, role, port):
        events.append((action, role, port))

    def reload_nginx():
        route = release.parse_route(origin.route.read_text())
        if route is None:
            if not origin.recovery_before_maintenance:
                origin.recovery_before_maintenance.append(origin.recovery.exists())
            events.append(("maintenance",))
        else:
            events.append(("route", route["release"], route["api_ports"]))
            if failure == "reload" and route["release"] == origin.candidate_name:
                raise RuntimeError("reload")

    def migrate(release_dir):
        events.append(("db", "migrate"))
        if failure == "db":
            raise RuntimeError("database")

    def health(port):
        events.append(("health", port))
        failed_health = {
            "health": "api",
            "worker-health": "worker",
            "scheduler-health": "scheduler",
        }
        role = failed_health.get(failure)
        if role and port == origin.desired_ports[role][0]:
            raise RuntimeError("health")

    def smoke(release_dir, ports):
        events.append(("smoke", release_dir.name))
        if failure == "smoke":
            raise RuntimeError("smoke")

    @contextlib.contextmanager
    def orchestration(release_dir, ports, rollback, warm=False):
        steps = policy.plan(release_dir, ports, rollback, warm)
        yield lambda timeout=15: next(steps)

    def probe_release(release_dir, queues):
        events.append(("preflight", release_dir.name, tuple(queues)))
        if probe_factory is not None:
            return probe_factory(release_dir, queues)
        return build_probe(
            queues, origin.applied_default, topology=origin.topology,
            non_empty=origin.non_empty, missing=origin.missing,
            failed=origin.failed_migration)

    with contextlib.ExitStack() as stack:
        stack.enter_context(patch.object(release, "ROOT", origin.root))
        stack.enter_context(patch.object(release, "CONFIG", origin.root))
        stack.enter_context(patch.object(release, "ROUTE", origin.route))
        stack.enter_context(patch.object(release, "UNITS_DIR", origin.root / "units"))
        stack.enter_context(patch.object(release, "install", return_value=origin.candidate))
        stack.enter_context(patch.object(release, "verify_java", side_effect=verify_java))
        stack.enter_context(patch.object(release, "ensure_port_available",
                                         side_effect=ensure_port_available))
        stack.enter_context(patch.object(release, "unit", side_effect=unit))
        stack.enter_context(patch.object(release, "unit_active", return_value=False))
        stack.enter_context(patch.object(release, "migrate", side_effect=migrate))
        stack.enter_context(patch.object(release, "reload_nginx", side_effect=reload_nginx))
        stack.enter_context(patch.object(release, "orchestration", orchestration))
        stack.enter_context(patch.object(release, "check_instances"))
        stack.enter_context(patch.object(release, "check_sites"))
        stack.enter_context(patch.object(policy, "health", side_effect=health))
        stack.enter_context(patch.object(policy, "smoke", side_effect=smoke))
        stack.enter_context(patch.object(release, "probe_release", side_effect=probe_release))
        yield origin


def action_events(origin):
    return [event for event in origin.events
            if event[0] not in ("preflight",)]


class ReleaseTest(unittest.TestCase):
    def test_rejects_links_and_wrong_revision(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            archive = root / "release.tgz"
            out = root / "out"
            out.mkdir()
            for unsafe in ("user-web/index.html", "../outside"):
                with tarfile.open(archive, "w:gz") as package:
                    link = tarfile.TarInfo(unsafe)
                    link.type = tarfile.SYMTYPE
                    link.linkname = "/etc/passwd"
                    package.addfile(link)
                with self.assertRaises(ValueError):
                    release.extract_payload(archive, out, SHA)
            with tarfile.open(archive, "w:gz") as package:
                for name in ("backend/backend-app.jar", "backend/maintenance.jar",
                             "user-web/index.html", "admin-web/index.html", "revision"):
                    data = b"other-sha\n"
                    member = tarfile.TarInfo(name)
                    member.size = len(data)
                    package.addfile(member, io.BytesIO(data))
            with self.assertRaisesRegex(ValueError, "revision mismatch"):
                release.extract_payload(archive, out, SHA)

    def test_atomic_write_fsyncs_file_and_parent_directory(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(release.os, "fsync") as fsync:
            target = Path(tmp) / "recovery.conf"
            release.atomic_write(target, "route\n")
            self.assertEqual(target.read_text(), "route\n")
            self.assertGreaterEqual(fsync.call_count, 2)

    def test_release_database_command_is_only_migrate(self):
        with patch.object(release, "run") as run:
            release.migrate(Path("/srv/project2/releases/candidate"))
        command = run.call_args.args
        self.assertEqual(command[4], "/opt/project2/java/bin/java")
        self.assertEqual(command[-3:-1], ("db", "migrate"))
        self.assertEqual(command[-1], "--env-file=/etc/project2/maintenance.env")

    def test_route_round_trip_and_multi_instance_upstream(self):
        ports = ports_for(2, 2)
        with patch.object(release, "ROOT", Path("/srv/project2")):
            route = release.nginx_route(CANDIDATE_NAME, ports)
        parsed = release.parse_route(route)
        self.assertEqual(parsed["release"], CANDIDATE_NAME)
        self.assertEqual(parsed["api_ports"], ("18180", "18181"))
        self.assertEqual(parsed["worker_ports"], ("18280", "18281"))
        self.assertEqual(parsed["scheduler_ports"], ("18380",))
        self.assertIn("server 127.0.0.1:18180;", route)
        self.assertIn("server 127.0.0.1:18181;", route)
        self.assertIn("keepalive 16;", route)
        self.assertIn(f"/releases/{CANDIDATE_NAME}", route)
        self.assertIsNone(release.parse_route("# project2-bootstrap\nupstream x {}\n"))
        with self.assertRaises(ValueError):
            release.parse_route(f"# project2-active 18180 {OLD_NAME}\n")
        with self.assertRaises(ValueError):
            release.parse_route("invalid\n")

    def test_deployment_settings_require_explicit_counts(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            write_config(root)
            with patch.object(release, "CONFIG", root):
                settings = release.deployment_settings()
            self.assertEqual(settings["api_ports"], ("18180", "18181"))
            self.assertEqual(settings["worker_ports"], ("18280", "18281"))
            self.assertEqual(settings["scheduler_ports"], ("18380",))
            write_config(root, api_count=3, worker_count=1)
            with patch.object(release, "CONFIG", root):
                settings = release.deployment_settings()
            self.assertEqual(settings["api_ports"], ("18180", "18181", "18182"))
            self.assertEqual(settings["worker_ports"], ("18280",))
            for bad in (None, "", "0", "9", "abc"):
                write_config(root, api_count=bad)
                with patch.object(release, "CONFIG", root):
                    with self.assertRaises(RuntimeError):
                        release.deployment_settings()
            (root / "application.env").write_text("APP_ENV=dev\n")
            with patch.object(release, "CONFIG", root):
                with self.assertRaisesRegex(RuntimeError, "APP_ENV=prod"):
                    release.deployment_settings()

    def test_seed_policy_matches_application(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(release, "CONFIG", Path(tmp)):
            root = Path(tmp)
            write_config(root)
            release.maintenance_settings()
            for key in release.SEED_POLICY:
                with self.subTest(key=key):
                    write_config(root, **{key: "8"})
                    with self.assertRaisesRegex(RuntimeError, key):
                        release.maintenance_settings()

    def test_missing_or_invalid_prices_and_qa_settings_stop_preflight(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(release, "CONFIG", Path(tmp)):
            root = Path(tmp)
            for key in (*release.CREDIT_LIMITS, *release.MODEL_RATES, *release.RETRIEVAL_RATIOS):
                for bad in (None, "", "NaN", "Infinity", "-0.1", "0.0000001" if key not in
                            release.RETRIEVAL_RATIOS else "1.1"):
                    with self.subTest(key=key, bad=bad):
                        write_config(root, **{key: bad})
                        with self.assertRaisesRegex(RuntimeError, key):
                            release.deployment_settings()
            for key in release.CREDIT_LIMITS:
                write_config(root, **{key: 0})
                with self.assertRaisesRegex(RuntimeError, key):
                    release.deployment_settings()
            write_config(root, **dict.fromkeys(release.MODEL_RATES, "0"))
            release.deployment_settings()
            for key, bad in (("QA_HISTORY_VECTOR_ENHANCEMENT_ENABLED", None),
                             ("QA_PLAN_MAX_SUBQUERIES", 9), ("QA_PLAN_TIMEOUT_MS", 120001)):
                write_config(root, **{key: bad})
                with self.assertRaisesRegex(RuntimeError, key):
                    release.deployment_settings()
            for bound in (None, 2561, 2562):
                write_config(root, DASHSCOPE_GENERAL_MODEL="qwen3.8-flash", LLM_VERIFIED_IMAGE_TOKEN_BOUND=bound)
                if bound == 2562:
                    release.deployment_settings()
                else:
                    with self.assertRaisesRegex(RuntimeError, "LLM_VERIFIED_IMAGE_TOKEN_BOUND"):
                        release.deployment_settings()

    def test_missing_or_invalid_limits_stop_preflight(self):
        with tempfile.TemporaryDirectory() as tmp, patch.object(release, "CONFIG", Path(tmp)):
            for key in release.ADMISSION_LIMITS:
                for bad in (None, "", -1, 0, "bad", 2**63):
                    with self.subTest(key=key, bad=bad):
                        write_config(Path(tmp), **{key: bad})
                        with self.assertRaisesRegex(RuntimeError, key):
                            release.deployment_settings()
            for key in release.MODEL_IDENTIFIERS:
                for bad in (None, "", "  "):
                    with self.subTest(key=key, bad=bad):
                        write_config(Path(tmp), **{key: bad})
                        with self.assertRaisesRegex(RuntimeError, key):
                            release.deployment_settings()
            write_config(Path(tmp), OUTBOX_RECOVERY_INTERVAL_MS=0)
            release.deployment_settings()
            for key, value in (("OUTBOX_RECOVERY_INTERVAL_MS", None), ("OUTBOX_PUBLISH_BATCH_SIZE", 1001),
                               ("LLM_THINKING_INPUT_LIMIT_TOKENS", 991809),
                               ("QA_PLAN_MAX_OUTPUT_TOKENS", 131073)):
                write_config(Path(tmp), **{key: value})
                with self.assertRaisesRegex(RuntimeError, key):
                    release.deployment_settings()
            write_config(Path(tmp), worker_count=None)
            with self.assertRaisesRegex(RuntimeError, "WORKER_INSTANCE_COUNT"):
                release.deployment_settings()
            write_config(Path(tmp), QA_SSE_MAX_CONCURRENT_READS=15)
            with self.assertRaisesRegex(RuntimeError, "QA_SSE_MAX_CONCURRENT_READS"):
                release.deployment_settings()
            write_config(Path(tmp), DASHSCOPE_RERANKER_MODEL="general")
            with self.assertRaisesRegex(RuntimeError, "distinct"):
                release.deployment_settings()
            write_config(Path(tmp), QA_MQ_SHARD_COUNT=2)
            with self.assertRaisesRegex(RuntimeError, "QA_MQ_SHARD_COUNT"):
                release.maintenance_settings()

    def test_probe_release_extracts_libraries_and_parses_json(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            work = root / "releases" / CANDIDATE_NAME
            (work / "backend").mkdir(parents=True)
            with zipfile.ZipFile(work / "backend" / "maintenance.jar", "w") as jar:
                jar.writestr("BOOT-INF/lib/postgresql-42.7.0.jar", b"pg")
                jar.writestr("BOOT-INF/lib/amqp-client-5.21.0.jar", b"amqp")
                jar.writestr("BOOT-INF/lib/slf4j-api-2.0.0.jar", b"slf4j")
                jar.writestr("BOOT-INF/lib/slf4j-simple-2.0.0.jar", b"simple")
                jar.writestr("BOOT-INF/lib/other.jar", b"other")
            helper = root / "ReleasePreflight.java"
            helper.write_text("class ReleasePreflight {}\n")
            (root / "maintenance.env").write_text("APP_ENV=prod\n")
            expected = build_probe(["project2.task.runtime.recover"],
                                   [("1", "V1__init.sql")])
            calls = []

            class Result:
                stdout = json.dumps(expected) + "\n"

            def fake_run(*args, **kwargs):
                calls.append((args, kwargs))
                classpath_arg = args[args.index("--class-path") + 1]
                self.assertEqual(len(classpath_arg.split(":")), 4)
                for path in classpath_arg.split(":"):
                    self.assertTrue(Path(path).is_file())
                self.assertIn("project2-maintenance", args)
                self.assertEqual(args[-2:], (str(root / "maintenance.env"),
                                             "project2.task.runtime.recover"))
                return Result()

            with patch.object(release, "PREFLIGHT_JAVA", helper), \
                    patch.object(release, "CONFIG", root), \
                    patch.object(release, "run", side_effect=fake_run):
                result = release.probe_release(work, ["project2.task.runtime.recover"])
            self.assertEqual(result, expected)
            self.assertEqual(len(calls), 1)

    def test_forward_migration_compatibility(self):
        old = [
            {"version": "1", "script": "V1__init.sql", "sha256": "a"},
            {"version": "2", "script": "V2__next.sql", "sha256": "b"},
        ]
        added = old + [{"version": "3", "script": "V3__new.sql", "sha256": "c"}]
        release.verify_forward_migrations(old, added)
        changed = [
            {"version": "1", "script": "V1__init.sql", "sha256": "a"},
            {"version": "2", "script": "V2__next.sql", "sha256": "changed"},
        ]
        with self.assertRaisesRegex(RuntimeError, "incompatible"):
            release.verify_forward_migrations(old, changed)
        with self.assertRaisesRegex(RuntimeError, "incompatible"):
            release.verify_forward_migrations(old, old[:1])
        downgraded = [{"version": "1", "script": "V1__init.sql", "sha256": "a"}]
        with self.assertRaisesRegex(RuntimeError, "incompatible"):
            release.verify_forward_migrations(old, downgraded)

    def test_activation_deploys_two_api_two_worker_one_scheduler(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            with patched(origin):
                release.activate(SHA, DIGEST, UPLOAD)
            events = origin.events
            self.assertEqual([event for event in events if event[0] == "db"], [("db", "migrate")])
            maintenance_index = events.index(("maintenance",))
            first_start = min(index for index, event in enumerate(events) if event[0] == "start")
            migrate_index = events.index(("db", "migrate"))
            self.assertLess(maintenance_index, first_start)
            self.assertLess(migrate_index, first_start)
            self.assertEqual(origin.recovery_before_maintenance, [True])
            starts = [event for event in events if event[0] == "start"]
            self.assertEqual(starts, [
                ("start", "worker", "18280"),
                ("start", "worker", "18281"),
                ("start", "scheduler", "18380"),
                ("start", "api", "18180"),
                ("start", "api", "18181"),
            ])
            self.assertLess(events.index(("stop", "scheduler", "18380")),
                            events.index(("start", "scheduler", "18380")))
            for role, ports in origin.desired_ports.items():
                for port in ports:
                    self.assertLess(events.index(("stop", role, port)), migrate_index)
                    self.assertLess(events.index(("disable", role, port)), migrate_index)
            health_ports = [event[1] for event in events if event[0] == "health"]
            self.assertEqual(health_ports, ["18180", "18181", "18280", "18281", "18380"])
            route_events = [event for event in events if event[0] == "route"]
            self.assertEqual(route_events, [("route", CANDIDATE_NAME, ("18180", "18181"))])
            self.assertIn(("smoke", CANDIDATE_NAME), events)
            smoke_index = events.index(("smoke", CANDIDATE_NAME))
            for role, ports in origin.desired_ports.items():
                for port in ports:
                    self.assertGreater(events.index(("enable", role, port)), smoke_index)
            slots = {
                entry.name: str(entry.resolve())
                for entry in (origin.root / "slots").iterdir() if entry.is_symlink()
            }
            self.assertEqual(set(slots), {"18180", "18181", "18280", "18281", "18380"})
            self.assertTrue(all(path == str(origin.candidate.resolve()) for path in slots.values()))
            active = release.parse_route(origin.route.read_text())
            self.assertEqual(active["release"], CANDIDATE_NAME)
            self.assertEqual(active["api_ports"], ("18180", "18181"))
            self.assertEqual(active["worker_ports"], ("18280", "18281"))
            self.assertEqual(active["scheduler_ports"], ("18380",))
            self.assertIn("127.0.0.1:18180", origin.route.read_text())
            self.assertIn("127.0.0.1:18181", origin.route.read_text())
            self.assertEqual(origin.previous.read_text(), origin.old_route_text)
            self.assertFalse(origin.recovery.exists())
            state = json.loads(origin.state_path.read_text())
            self.assertEqual(state["active"]["release"], CANDIDATE_NAME)
            self.assertEqual(state["active"]["schemaVersion"], "2")
            self.assertEqual(state["active"]["mqProtocolVersion"], 1)
            self.assertEqual(state["active"]["topologyVersion"], "topology-1")
            self.assertEqual(state["active"]["apiPorts"], ["18180", "18181"])
            self.assertEqual(state["active"]["workerPorts"], ["18280", "18281"])
            self.assertEqual(state["active"]["schedulerPorts"], ["18380"])

    def test_adjustable_instance_counts_start_all_roles(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp), initial=True, api_count=3, worker_count=1)
            with patched(origin):
                release.activate(SHA, DIGEST, UPLOAD)
            starts = [event for event in origin.events if event[0] == "start"]
            self.assertEqual(starts, [
                ("start", "worker", "18280"),
                ("start", "scheduler", "18380"),
                ("start", "api", "18180"),
                ("start", "api", "18181"),
                ("start", "api", "18182"),
            ])
            health_ports = [event[1] for event in origin.events if event[0] == "health"]
            self.assertEqual(health_ports, ["18180", "18181", "18182", "18280", "18380"])
            route = origin.route.read_text()
            for port in ("18180", "18181", "18182"):
                self.assertIn(f"server 127.0.0.1:{port};", route)
            state = json.loads(origin.state_path.read_text())
            self.assertEqual(state["active"]["apiPorts"], ["18180", "18181", "18182"])
            self.assertEqual(state["active"]["workerPorts"], ["18280"])

    def test_initial_empty_install_has_no_recovery_marker(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp), initial=True)
            with patched(origin):
                release.activate(SHA, DIGEST, UPLOAD)
            self.assertFalse(origin.recovery.exists())
            self.assertEqual(origin.recovery_before_maintenance, [False])
            self.assertEqual(origin.previous.read_text(), origin.old_route_text)
            active = release.parse_route(origin.route.read_text())
            self.assertEqual(active["release"], CANDIDATE_NAME)
            self.assertIn(("smoke", CANDIDATE_NAME), origin.events)

    def test_shipped_contract_uses_maintenance_even_with_identical_migrations(self):
        contract = json.loads((DEPLOY / "release-contract.json").read_text())
        cases = [(dict(contract, coexistenceVersion=1), bank) for bank in release.API_BANKS]
        for previous, bank in [*cases, (contract, release.API_BANKS[0])]:
            with self.subTest(previous=previous.get("coexistenceVersion"), bank=bank), \
                    tempfile.TemporaryDirectory() as tmp:
                origin = Origin(Path(tmp), old_contract=previous, contract=contract, old_api_ports=bank)
                with patched(origin), patch.object(release, "warm_switch") as warm, \
                        patch.object(release, "drain_api") as drain:
                    release.activate(SHA, DIGEST, UPLOAD)
                    warm.assert_not_called()
                    drain.assert_not_called()
                order = [("maintenance",), *(("stop", "api", port) for port in bank), ("db", "migrate"),
                         ("start", "api", "18180"), ("health", "18181"),
                         ("route", CANDIDATE_NAME, release.API_BANKS[0]), ("smoke", CANDIDATE_NAME)]
                positions = [origin.events.index(event) for event in order]
                self.assertEqual(positions, sorted(positions))
                self.assertFalse((origin.root / "warm-pending").exists())
                self.assertFalse(origin.recovery.exists())

    def test_missing_release_messaging_contract_is_rejected(self):
        with tempfile.TemporaryDirectory() as tmp:
            work = make_release(Path(tmp), OLD_NAME, contract=None)
            with self.assertRaisesRegex(RuntimeError, "contract is missing"):
                release.load_contract(work)

    def test_preflight_database_mismatch_refuses_before_maintenance(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))

            def bad_probe(release_dir, queues):
                return build_probe(queues, origin.applied_default + [("99", "V99__unknown.sql")])

            with patched(origin, probe_factory=bad_probe):
                with self.assertRaisesRegex(RuntimeError, "missing applied"):
                    release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(action_events(origin), [])
            self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertFalse(origin.recovery.exists())
            self.assertFalse(origin.previous.exists())

    def test_preflight_missing_queue_refuses_before_maintenance(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            origin.missing = ("project2.task.runtime.recover",)
            with patched(origin):
                with self.assertRaisesRegex(RuntimeError, "missing or inaccessible"):
                    release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(action_events(origin), [])
            self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertFalse(origin.recovery.exists())

    def test_semantic_queues_are_required_before_maintenance(self):
        contract = json.loads((DEPLOY / "release-contract.json").read_text())
        for queue in (*SEMANTIC_WORK, SEMANTIC_DEAD):
            with self.subTest(queue=queue), tempfile.TemporaryDirectory() as tmp:
                origin = Origin(Path(tmp), contract=contract)
                origin.missing = (queue,)
                with patched(origin), self.assertRaisesRegex(RuntimeError, "missing or inaccessible"):
                    release.activate(SHA, DIGEST, UPLOAD)
                self.assertEqual(action_events(origin), [])
                self.assertEqual(origin.route.read_text(), origin.old_route_text)
                self.assertFalse(origin.recovery.exists())

    def test_rollback_requires_empty_semantic_work_but_preserves_dead_letters(self):
        contract = json.loads((DEPLOY / "release-contract.json").read_text())
        for queue in SEMANTIC_WORK:
            with self.subTest(queue=queue), tempfile.TemporaryDirectory() as tmp:
                origin = Origin(Path(tmp), contract=contract)
                current = origin.set_candidate_active()
                origin.non_empty = (queue,)
                with patched(origin), self.assertRaisesRegex(RuntimeError, "in-flight work"):
                    release.rollback()
                self.assertEqual(action_events(origin), [])
                self.assertEqual(origin.route.read_text(), current)
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp), contract=contract)
            origin.set_candidate_active()
            origin.non_empty = (SEMANTIC_DEAD,)
            with patched(origin):
                release.rollback()
            self.assertEqual(origin.route.read_text(), origin.old_route_text)

    def test_preflight_mq_protocol_mismatch_refuses_before_maintenance(self):
        with tempfile.TemporaryDirectory() as tmp:
            old_contract = dict(DEFAULT_CONTRACT, mqProtocolVersion=2)
            origin = Origin(Path(tmp), old_contract=old_contract)
            with patched(origin):
                with self.assertRaisesRegex(RuntimeError, "MQ protocol version"):
                    release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertFalse(origin.recovery.exists())
            self.assertNotIn(("db", "migrate"), origin.events)

    def test_preflight_failed_probe_reports_no_secrets(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))

            def bad_probe(release_dir, queues):
                raise RuntimeError("Release compatibility preflight failed")

            with patched(origin, probe_factory=bad_probe):
                with self.assertRaises(RuntimeError) as caught:
                    release.activate(SHA, DIGEST, UPLOAD)
            message = str(caught.exception)
            self.assertNotIn("secret", message)
            self.assertEqual(origin.route.read_text(), origin.old_route_text)

    def test_missing_java_preserves_previous_route(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            with patched(origin, failure="java"):
                with self.assertRaises(RuntimeError):
                    release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(origin.events, [])
            self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertFalse(origin.recovery.exists())

    def test_occupied_port_enters_maintenance_without_migration(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            with patched(origin, failure="port"):
                with self.assertRaises(RuntimeError):
                    release.activate(SHA, DIGEST, UPLOAD)
            self.assertNotIn(("db", "migrate"), origin.events)
            self.assertEqual([event for event in origin.events if event[0] == "start"], [])
            self.assertIsNone(release.parse_route(origin.route.read_text()))
            self.assertTrue(origin.recovery.exists())
            self.assertEqual(origin.recovery.read_text(), origin.old_route_text)
            slots = {
                entry.name: str(entry.resolve())
                for entry in (origin.root / "slots").iterdir() if entry.is_symlink()
            }
            self.assertTrue(all(path == str(origin.old_release.resolve()) for path in slots.values()))

    def test_failed_migration_never_starts_candidate_and_preserves_slots(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            with patched(origin, failure="db"):
                with self.assertRaises(RuntimeError):
                    release.activate(SHA, DIGEST, UPLOAD)
                self.assertNotIn(("start", "api", "18180"), origin.events)
                self.assertIsNone(release.parse_route(origin.route.read_text()))
                self.assertTrue(origin.recovery.exists())
                self.assertEqual(origin.recovery.read_text(), origin.old_route_text)
                self.assertFalse(origin.previous.exists())
                slots = {
                    entry.name: str(entry.resolve())
                    for entry in (origin.root / "slots").iterdir() if entry.is_symlink()
                }
                self.assertTrue(all(path == str(origin.old_release.resolve())
                                    for path in slots.values()))
                before = len(origin.events)
                with self.assertRaisesRegex(RuntimeError, "Maintenance mode"):
                    release.activate(SHA, DIGEST, UPLOAD)
                self.assertEqual(origin.events[before:], [])
                self.assertIsNone(release.parse_route(origin.route.read_text()))
                self.assertTrue(origin.recovery.exists())

    def test_failed_candidate_health_keeps_maintenance_without_auto_restore(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            with patched(origin, failure="health"):
                with self.assertRaises(RuntimeError):
                    release.activate(SHA, DIGEST, UPLOAD)
            self.assertIn(("health", "18180"), origin.events)
            self.assertNotIn(("route", CANDIDATE_NAME, ("18180", "18181")), origin.events)
            self.assertIsNone(release.parse_route(origin.route.read_text()))
            self.assertTrue(origin.recovery.exists())
            self.assertEqual(origin.recovery.read_text(), origin.old_route_text)
            self.assertFalse(origin.previous.exists())
            tail = origin.events[-5:]
            self.assertTrue(any(event[0] == "stop" for event in tail))
            self.assertTrue(any(event[0] == "disable" for event in tail))
            self.assertNotIn("start", [event[0] for event in origin.events if event[0] == "start"
                                       and event[1] == "api" and event[2] == "18180"
                                       and origin.events.index(event) > origin.events.index(("health", "18180"))])

    def test_async_role_not_ready_keeps_maintenance(self):
        for role in ("worker", "scheduler"):
            with self.subTest(role=role), tempfile.TemporaryDirectory() as tmp:
                origin = Origin(Path(tmp))
                with patched(origin, failure=f"{role}-health"):
                    with self.assertRaises(RuntimeError):
                        release.activate(SHA, DIGEST, UPLOAD)
                self.assertIn(("health", origin.desired_ports[role][0]), origin.events)
                self.assertFalse(any(event[0] == "route" and event[1] == CANDIDATE_NAME
                                     for event in origin.events))
                self.assertIsNone(release.parse_route(origin.route.read_text()))
                self.assertTrue(origin.recovery.exists())
                self.assertEqual(origin.recovery.read_text(), origin.old_route_text)
                self.assertNotIn("enable", [event[0] for event in origin.events])

    def test_health_rejects_down_and_http_errors(self):
        with patch.object(policy, "run") as curl, patch.object(policy.time, "sleep"):
            curl.return_value.stdout = '{"status":"DOWN"}'
            with self.assertRaises(RuntimeError):
                policy.health("18280")
            self.assertIn("http://127.0.0.1:18280/readyz", curl.call_args.args)
            curl.side_effect = release.subprocess.CalledProcessError(22, "curl")
            with self.assertRaises(RuntimeError):
                policy.health("18380")
            self.assertIn("http://127.0.0.1:18380/readyz", curl.call_args.args)

    def test_failed_smoke_keeps_maintenance(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            with patched(origin, failure="smoke"):
                with self.assertRaises(RuntimeError):
                    release.activate(SHA, DIGEST, UPLOAD)
            self.assertIn(("route", CANDIDATE_NAME, ("18180", "18181")), origin.events)
            self.assertIn(("smoke", CANDIDATE_NAME), origin.events)
            self.assertIsNone(release.parse_route(origin.route.read_text()))
            self.assertTrue(origin.recovery.exists())
            self.assertEqual(origin.recovery.read_text(), origin.old_route_text)
            self.assertFalse(origin.previous.exists())
            self.assertEqual([event for event in origin.events if event[0] == "enable"], [])

    def test_nginx_reload_failure_keeps_maintenance_without_auto_restore(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            with patched(origin, failure="reload"):
                with self.assertRaises(RuntimeError):
                    release.activate(SHA, DIGEST, UPLOAD)
            self.assertIn(("route", CANDIDATE_NAME, ("18180", "18181")), origin.events)
            self.assertIsNone(release.parse_route(origin.route.read_text()))
            self.assertTrue(origin.recovery.exists())
            self.assertEqual(origin.recovery.read_text(), origin.old_route_text)
            self.assertFalse(origin.previous.exists())
            self.assertEqual([event for event in origin.events if event[0] == "enable"], [])

    def test_retry_after_hard_interrupt_refused_and_preserves_recovery_slot(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            origin.recovery.write_text(origin.old_route_text)
            origin.route.write_text((Path(tmp) / "maintenance-nginx.conf").read_text())
            with patched(origin):
                with self.assertRaisesRegex(RuntimeError, "Maintenance mode"):
                    release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(origin.events, [])
            self.assertIsNone(release.parse_route(origin.route.read_text()))
            self.assertTrue(origin.recovery.exists())
            slots = {
                entry.name: str(entry.resolve())
                for entry in (origin.root / "slots").iterdir() if entry.is_symlink()
            }
            self.assertTrue(all(path == str(origin.old_release.resolve()) for path in slots.values()))

    def test_same_active_release_is_idempotent(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            origin.set_candidate_active()
            with patched(origin):
                release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(origin.events, [])
            self.assertFalse(origin.recovery.exists())

    def test_same_route_without_recorded_activation_is_not_success(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp), initial=True)
            origin.route.write_text(origin.active_route_text())
            with patched(origin), self.assertRaisesRegex(RuntimeError, "Deployment state"):
                release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(origin.events, [])

    def test_lock_prevents_overlapping_release(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            lock = (root / "release.lock").open("w")
            fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
            try:
                with patch.object(release, "ROOT", root):
                    with self.assertRaises(BlockingIOError):
                        release.main([SHA, DIGEST, str(UPLOAD)])
            finally:
                lock.close()

    def test_rollback_after_failed_activation_restores_old_without_migration(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            with patched(origin, failure="db"):
                with self.assertRaises(RuntimeError):
                    release.activate(SHA, DIGEST, UPLOAD)
                origin.events.clear()
                release.rollback()
            self.assertNotIn(("db", "migrate"), origin.events)
            self.assertIn(("preflight", OLD_NAME, tuple(sorted(
                set(DEFAULT_CONTRACT["requiredQueues"]) | set(DEFAULT_CONTRACT["drainQueues"])))),
                origin.events)
            starts = [event for event in origin.events if event[0] == "start"]
            self.assertEqual(starts, [
                ("start", "worker", "18280"),
                ("start", "worker", "18281"),
                ("start", "scheduler", "18380"),
                ("start", "api", "18180"),
                ("start", "api", "18181"),
            ])
            active = release.parse_route(origin.route.read_text())
            self.assertEqual(active["release"], OLD_NAME)
            self.assertEqual(active["api_ports"], ("18180", "18181"))
            self.assertFalse(origin.recovery.exists())
            self.assertIn(("smoke", OLD_NAME), origin.events)
            slots = {
                entry.name: str(entry.resolve())
                for entry in (origin.root / "slots").iterdir() if entry.is_symlink()
            }
            self.assertTrue(all(path == str(origin.old_release.resolve()) for path in slots.values()))
            state = json.loads(origin.state_path.read_text())
            self.assertEqual(state["active"]["release"], OLD_NAME)

    def test_rollback_from_active_release_restores_previous_route(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            current_route = origin.set_candidate_active()
            with patched(origin):
                origin.events.clear()
                release.rollback()
            self.assertNotIn(("db", "migrate"), origin.events)
            active = release.parse_route(origin.route.read_text())
            self.assertEqual(active["release"], OLD_NAME)
            self.assertEqual(origin.previous.read_text(), current_route)
            self.assertFalse(origin.recovery.exists())
            self.assertEqual(origin.events[-1][0], "enable")
            state = json.loads(origin.state_path.read_text())
            self.assertEqual(state["active"]["release"], OLD_NAME)

    def test_activation_requires_state_for_existing_route(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp), with_state=False)
            with patched(origin), self.assertRaisesRegex(RuntimeError, "Deployment state"):
                release.activate(SHA, DIGEST, UPLOAD)
            self.assertEqual(origin.route.read_text(), origin.old_route_text)
            self.assertEqual(action_events(origin), [])

    def test_rollback_requires_recorded_target_and_topology(self):
        for missing in ("target", "topologyVersion", "mqProtocolVersion"):
            with self.subTest(missing=missing), tempfile.TemporaryDirectory() as tmp:
                origin = Origin(Path(tmp))
                current = origin.set_candidate_active()
                state = json.loads(origin.state_path.read_text())
                if missing == "target":
                    del state["releases"][OLD_NAME]
                else:
                    del state["releases"][OLD_NAME][missing]
                origin.state_path.write_text(json.dumps(state))
                with patched(origin), self.assertRaisesRegex(RuntimeError, "target|topology"):
                    release.rollback()
                self.assertEqual(origin.route.read_text(), current)
                self.assertEqual(origin.events, [])

    def test_rollback_refuses_newer_database_schema(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            origin.recovery.write_text(origin.old_route_text)
            origin.route.write_text((Path(tmp) / "maintenance-nginx.conf").read_text())

            def bad_probe(release_dir, queues):
                return build_probe(queues, origin.applied_default + [("99", "V99__unknown.sql")])

            with patched(origin, probe_factory=bad_probe):
                with self.assertRaisesRegex(RuntimeError, "rollback target"):
                    release.rollback()
            self.assertEqual(origin.events[0][0], "preflight")
            self.assertIsNone(release.parse_route(origin.route.read_text()))
            self.assertTrue(origin.recovery.exists())

    def test_rollback_refuses_topology_change(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            origin.recovery.write_text(origin.old_route_text)
            origin.route.write_text((Path(tmp) / "maintenance-nginx.conf").read_text())

            def bad_probe(release_dir, queues):
                return build_probe(queues, origin.applied_default, topology="topology-2")

            with patched(origin, probe_factory=bad_probe):
                with self.assertRaisesRegex(RuntimeError, "topology version"):
                    release.rollback()
            self.assertNotIn("start", [event[0] for event in origin.events])
            self.assertTrue(origin.recovery.exists())

    def test_rollback_refuses_inflight_new_queue_work(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            origin.recovery.write_text(origin.old_route_text)
            origin.route.write_text((Path(tmp) / "maintenance-nginx.conf").read_text())
            origin.non_empty = ("project2.task.runtime.recover",)
            with patched(origin):
                with self.assertRaisesRegex(RuntimeError, "in-flight work"):
                    release.rollback()
            self.assertNotIn("start", [event[0] for event in origin.events])
            self.assertTrue(origin.recovery.exists())

    def test_rollback_refuses_incompatible_mq_protocol(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp), contract=dict(DEFAULT_CONTRACT, mqProtocolVersion=2))
            origin.set_candidate_active(protocol=2)
            with patched(origin):
                origin.events.clear()
                with self.assertRaisesRegex(RuntimeError, "MQ protocol version"):
                    release.rollback()
            self.assertEqual(origin.events, [])
            active = release.parse_route(origin.route.read_text())
            self.assertEqual(active["release"], CANDIDATE_NAME)

    def test_failed_rollback_keeps_maintenance_and_recovery(self):
        with tempfile.TemporaryDirectory() as tmp:
            origin = Origin(Path(tmp))
            origin.recovery.write_text(origin.old_route_text)
            origin.route.write_text((Path(tmp) / "maintenance-nginx.conf").read_text())
            with patched(origin, failure="smoke"):
                with self.assertRaises(RuntimeError):
                    release.rollback()
            self.assertIsNone(release.parse_route(origin.route.read_text()))
            self.assertTrue(origin.recovery.exists())
            self.assertEqual(origin.recovery.read_text(), origin.old_route_text)

    def test_smoke_checks_both_spas_deep_links_and_auth_boundaries(self):
        with tempfile.TemporaryDirectory() as tmp:
            work = Path(tmp) / "release"
            (work / "user-web").mkdir(parents=True)
            (work / "admin-web").mkdir(parents=True)
            (work / "user-web" / "sw.js").write_text("self.addEventListener('install',()=>{});")
            responses = {
                ("kejian.iy88.site", "/"): (200, '<div id="root"></div>'),
                ("kejian.iy88.site", "/courses"): (200, '<div id="root"></div>'),
                ("admin.kejian.iy88.site", "/"): (200, '<div id="root"></div>'),
                ("admin.kejian.iy88.site", "/accounts"): (200, '<div id="root"></div>'),
                ("kejian.iy88.site", "/api/v1/account/session"): (401, "{}"),
                ("admin.kejian.iy88.site", "/api/v1/admin/accounts"): (403, "{}"),
                ("kejian.iy88.site", "/sw.js"): (200, "sw"),
                ("admin.kejian.iy88.site", "/sw.js"): (404, ""),
            }
            with patch.object(policy, "http_get", side_effect=lambda path, host: responses[(host, path)]):
                policy.smoke(work, ports_for(2, 2))
            responses[("admin.kejian.iy88.site", "/accounts")] = (500, "")
            with patch.object(policy, "http_get", side_effect=lambda path, host: responses[(host, path)]):
                with self.assertRaisesRegex(RuntimeError, "smoke failed"):
                    policy.smoke(work, ports_for(2, 2))

    def test_role_units_and_release_contract_are_static_and_consistent(self):
        for role, template in release.ROLE_UNITS.items():
            text = (DEPLOY / "systemd" / template).read_text()
            self.assertIn(f"Environment=APP_ROLE={role}", text)
            self.assertIn("Environment=APP_BACKEND_PORT=%i", text)
            self.assertIn("WorkingDirectory=/srv/project2/slots/%i", text)
            self.assertIn("--env-file=/etc/project2/application.env", text)
            self.assertNotIn("--APP_BACKEND_PORT", text)
        contract = json.loads((DEPLOY / "release-contract.json").read_text())
        self.assertEqual(contract["mqProtocolVersion"], 1)
        self.assertIn("project2.task.runtime.recover", contract["requiredQueues"])
        self.assertIn("project2.task.statistics.material-open", contract["requiredQueues"])
        qa_queues = {
            "project2.task.qa.generation.0",
            "project2.task.qa.deadline.0",
            "project2.task.qa.title.0",
            "project2.task.model.query-embedding.0",
            "project2.task.model.rerank.0",
            "project2.task.model.generate.0",
            "project2.task.model.completed.qa.0",
            "project2.event.qa.question-accepted.statistics.0",
        }
        self.assertTrue(qa_queues <= set(contract["requiredQueues"]))
        self.assertTrue(qa_queues <= set(contract["drainQueues"]))
        self.assertTrue(set(contract["drainQueues"]) <= set(contract["requiredQueues"]))
        package = (DEPLOY / "package-release.sh").read_text()
        self.assertIn("release-contract.json", package)
        routes = (DEPLOY / "nginx" / "project2-api-routes.conf").read_text()
        self.assertIn("proxy_next_upstream", routes)


if __name__ == "__main__":
    unittest.main()
