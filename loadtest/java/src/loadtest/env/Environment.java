package loadtest.env;

import static loadtest.env.RunConfiguration.require;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;

public final class Environment {
    private Environment() {}

    public static void main(String[] args) {
        int result = run(args, System.err);
        if (result == 0) {
            System.out.println("Load test environment " + switch (args[0]) {
                case "preflight" -> "preflight passed";
                case "init" -> "initialized";
                default -> "cleaned";
            });
        } else {
            System.exit(result);
        }
    }

    static int run(String[] args, PrintStream report) {
        if (args.length != 4 || !List.of("preflight", "init", "cleanup").contains(args[0])) {
            report.println("Usage: preflight|init|cleanup <backend/.env.dev> <loadtest/.env.admin> <absolute-run-dir>");
            return 2;
        }
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        try (var sink = new PrintStream(OutputStream.nullOutputStream())) {
            // Dependency diagnostics can expose connection details. Report only safe failures.
            System.setOut(sink);
            System.setErr(sink);
            Path run = Path.of(args[3]);
            String id = RunConfiguration.identifier(run);
            if ("preflight".equals(args[0])) {
                services(args, id).preflight();
                return 0;
            }
            try (var lock = FileChannel.open(run.resolve(".environment.lock"),
                    Set.of(StandardOpenOption.CREATE, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS),
                    PosixFilePermissions.asFileAttribute(RunConfiguration.PRIVATE_FILE));
                    var held = lock.tryLock()) {
                require(held != null, "Environment operation already in progress for this run");
                if ("cleanup".equals(args[0])) {
                    cleanup(args, run, id, report);
                } else {
                    initialize(args, run, id);
                }
            }
            return 0;
        } catch (Exception failure) {
            report.println(diagnostic("Environment", failure));
            return 1;
        } finally {
            System.setOut(originalOut);
            System.setErr(originalErr);
        }
    }

    private static Properties runtime(Path dev, String id) throws IOException {
        Path schemaPath = dev.toAbsolutePath().resolveSibling(".env.dev.example");
        var schema = RunConfiguration.read(schemaPath, false);
        return RunConfiguration.derive(RunConfiguration.read(dev, false), schema, id);
    }

    private static Properties admin(String[] args) throws IOException {
        return RunConfiguration.read(Path.of(args[2]), true);
    }

    private static Services services(String[] args, String id) throws Exception {
        return new Services(runtime(Path.of(args[1]), id), admin(args));
    }

    private static void initialize(String[] args, Path run, String id) throws Exception {
        var services = services(args, id);
        try (var lock = services.postgres.lockRun()) {
            var plan = services.preflight();
            var ownership = Ownership.start(run, id, services.runtime);
            at(PostgresResources.COMPONENT, () -> services.postgres.initialize(plan.postgres, ownership));
            at(RabbitResources.COMPONENT, () -> services.rabbit.initialize(plan.rabbit, ownership));
            at(SearchResources.COMPONENT, () -> services.search.initialize(plan.search, ownership));
            at(RedisResources.COMPONENT, () -> services.redis.reserve(plan.redis, ownership));
            at(OssResources.COMPONENT, () -> services.oss.reserve(ownership));
            ownership.state("ready");
        }
    }

    private static void cleanup(String[] args, Path run, String id, PrintStream report) throws Exception {
        if (Files.notExists(run.resolve(RunConfiguration.MANIFEST_FILE), LinkOption.NOFOLLOW_LINKS)) {
            require(Files.notExists(run.resolve(RunConfiguration.RUNTIME_FILE), LinkOption.NOFOLLOW_LINKS),
                    "Runtime file exists without an ownership manifest");
            return;
        }
        var ownership = Ownership.open(run, id);
        var state = ownership.state();
        if ("cleaned".equals(state)) {
            eraseRuntime(ownership, run);
            return;
        }
        require(state != null && Set.of("initializing", "ready", "cleaning").contains(state), "Unknown run ownership state");
        Properties runtime = ownership.runtime();
        Properties expected = runtime(Path.of(args[1]), id);
        for (String key : RunConfiguration.TARGET_KEYS) {
            require(Objects.equals(runtime.getProperty(key), expected.getProperty(key)),
                    "Development target or run configuration changed since initialization");
        }
        var services = new Services(runtime, admin(args));
        try (var lock = services.postgres.lockRun()) {
            cleanOwned(run, ownership, report, services);
        }
    }

    private static void cleanOwned(Path run, Ownership ownership, PrintStream report, Services services)
            throws Exception {
        ownership.state("cleaning");

        boolean rabbit = delete(ownership, RabbitResources.COMPONENT, () -> services.rabbit.cleanup(ownership), report);
        boolean postgres = delete(ownership, PostgresResources.COMPONENT, () -> services.postgres.cleanup(ownership), report);
        if (!rabbit || !postgres) {
            throw incomplete();
        }
        boolean search = delete(ownership, SearchResources.COMPONENT, () -> services.search.cleanup(ownership), report);
        boolean redis = delete(ownership, RedisResources.COMPONENT, () -> services.redis.cleanup(ownership), report);
        boolean oss = delete(ownership, OssResources.COMPONENT, () -> services.oss.cleanup(ownership), report);
        if (!search || !redis || !oss) {
            throw incomplete();
        }
        ownership.state("cleaned");
        eraseRuntime(ownership, run);
    }

    private static StageFailure incomplete() {
        return new StageFailure("Cleanup incomplete. Resolve the reported service errors and retry this run.");
    }

    private static void eraseRuntime(Ownership ownership, Path run) throws IOException {
        var runtime = run.resolve(RunConfiguration.RUNTIME_FILE);
        if (Files.exists(runtime, LinkOption.NOFOLLOW_LINKS)) {
            ownership.runtime();
            Files.delete(runtime);
        }
    }

    private static boolean delete(Ownership ownership, String component, CheckedAction cleanup, PrintStream report) {
        if (!ownership.needsCleanup(component)) {
            return true;
        }
        try {
            cleanup.run();
            ownership.completed(component);
            return true;
        } catch (Exception failure) {
            report.println(diagnostic(component, failure));
            return false;
        }
    }

    private static void at(String stage, CheckedAction action) throws StageFailure {
        valueAt(stage, () -> {
            action.run();
            return null;
        });
    }

    private static <T> T valueAt(String stage, CheckedValue<T> action) throws StageFailure {
        try {
            return action.get();
        } catch (Exception failure) {
            throw new StageFailure(diagnostic(stage, failure));
        }
    }

    private static String diagnostic(String stage, Exception failure) {
        if (failure instanceof InterruptedException) {
            Thread.currentThread().interrupt();
        }
        if (failure instanceof RunConfiguration.ValidationFailure) {
            return stage + " failed. " + failure.getMessage();
        }
        if (failure instanceof SQLException sql && sql.getSQLState() != null && sql.getSQLState().matches("[A-Z0-9]{5}")) {
            return stage + " failed (PostgreSQL SQLSTATE " + sql.getSQLState() + ").";
        }
        if (failure instanceof StageFailure) {
            return failure.getMessage();
        }
        return stage + " failed (" + failure.getClass().getSimpleName() + ").";
    }

    private static final class Services {
        private final Properties runtime;
        private final PostgresResources postgres;
        private final RabbitResources rabbit;
        private final SearchResources search;
        private final RedisResources redis;
        private final OssResources oss;

        private Services(Properties runtime, Properties admin) throws StageFailure {
            this.runtime = runtime;
            postgres = valueAt(PostgresResources.COMPONENT, () -> new PostgresResources(runtime, admin));
            rabbit = valueAt(RabbitResources.COMPONENT, () -> new RabbitResources(runtime, admin));
            search = valueAt(SearchResources.COMPONENT, () -> new SearchResources(runtime, admin));
            redis = valueAt(RedisResources.COMPONENT, () -> new RedisResources(runtime));
            oss = valueAt(OssResources.COMPONENT, () -> new OssResources(runtime));
        }

        private Plan preflight() throws StageFailure {
            String postgresIdentity = valueAt(PostgresResources.COMPONENT, postgres::preflight);
            String rabbitIdentity = valueAt(RabbitResources.COMPONENT, rabbit::preflight);
            String searchIdentity = valueAt(SearchResources.COMPONENT, search::preflight);
            String redisIdentity = valueAt(RedisResources.COMPONENT, redis::preflight);
            at(OssResources.COMPONENT, oss::preflight);
            return new Plan(postgresIdentity, rabbitIdentity, searchIdentity, redisIdentity);
        }
    }

    private record Plan(String postgres, String rabbit, String search, String redis) {}

    @FunctionalInterface
    private interface CheckedAction {
        void run() throws Exception;
    }

    @FunctionalInterface
    private interface CheckedValue<T> {
        T get() throws Exception;
    }

    private static final class StageFailure extends Exception {
        StageFailure(String diagnostic) {
            super(diagnostic);
        }
    }
}
