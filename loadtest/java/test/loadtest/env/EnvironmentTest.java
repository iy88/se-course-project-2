package loadtest.env;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Comparator;
import java.util.Properties;

public final class EnvironmentTest {
    private static final String ID = "1234567890abcdef";
    private static final String OTHER = "1234567890abcdee";

    public static void main(String[] arguments) throws Exception {
        Path root = Files.createTempDirectory("project2-environment-test").toRealPath();
        try {
            deriveIsolatedEnvironment();
            rejectUnsafeTargets();
            trackOwnership(root);
            rejectInvalidCliWithoutConnecting(root);
            System.out.println("Environment tests passed");
        } finally {
            try (var paths = Files.walk(root)) {
                for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                    Files.delete(path);
                }
            }
        }
    }

    private static void deriveIsolatedEnvironment() {
        var dev = development();
        var schema = (Properties) dev.clone();
        dev.setProperty("POSTGRES_ADMIN_PASSWORD", "synthetic-admin-secret");
        var first = RunConfiguration.derive(dev, schema, ID);
        var second = RunConfiguration.derive(dev, schema, OTHER);
        for (String task : java.util.List.of("VECTOR", "NETWORK", "PERSONAL", "CORPUS")) {
            expect("1".equals(first.getProperty("SEMANTIC_" + task + "_WINDOW_SECONDS")), "short " + task + " window");
        }
        expect(!first.equals(second), "run settings differ");
        expect("jdbc:postgresql://127.0.0.1:5432/p2lt_1234567890abcdef".equals(first.getProperty("DATABASE_URL")),
                "dedicated database URL");
        expect("project2-loadtest/1234567890abcdef".equals(first.getProperty("OSS_PREFIX")), "run OSS prefix");
        expect("qwen-test".equals(first.getProperty("DASHSCOPE_GENERAL_MODEL")), "model identifier retained");
        expect(first.getProperty("DASHSCOPE_BASE_URL").startsWith("http://127.0.0.1:"), "local model URL");
        expect("127.0.0.1".equals(first.getProperty("SMTP_HOST")), "local SMTP");
        expect(!first.containsKey("POSTGRES_ADMIN_PASSWORD"), "administrator password excluded");
        expect(!first.containsValue("synthetic-model-secret") && !first.containsValue("synthetic-smtp-secret")
                && !first.containsValue("synthetic-login-secret"), "credentials replaced");
        expect(!first.getProperty("SESSION_ENTRY_SIGNING_KEY").equals(second.getProperty("SESSION_ENTRY_SIGNING_KEY")),
                "distinct signing keys");
        expect(dev.getProperty("DATABASE_URL").endsWith("/kejian"), "development configuration unchanged");
    }

    private static void rejectUnsafeTargets() throws Exception {
        for (String[] change : new String[][] {
                {"APP_ENV", "prod"},
                {"DATABASE_URL", "jdbc:postgresql://example.invalid:5432/kejian"},
                {"DATABASE_URL", "jdbc:postgresql://127.0.0.1:5432/kejian?options=remote"},
                {"REDIS_URL", "redis://10.0.0.1:6379/0"},
                {"REDIS_URL", "redis://127.0.0.1:6379/0?host=example.invalid"},
                {"RABBITMQ_HOST", "localhost.example.invalid"},
                {"RABBITMQ_MANAGEMENT_URL", "http://foo:bar@127.0.0.1:15672"},
                {"ELASTICSEARCH_URL", "http://127.0.0.1:9200/extra"},
                {"OSS_ENDPOINT", "https://oss-example.aliyuncs.com.example.invalid"},
                {"OSS_PREFIX", "project2-loadtest"},
                {"ELASTICSEARCH_INDEX_PREFIX", "rag-chunks-glt-"}
        }) {
            var dev = development();
            dev.setProperty(change[0], change[1]);
            rejected(() -> RunConfiguration.derive(dev, dev, ID));
        }
    }

    private static void trackOwnership(Path root) throws Exception {
        Path run = privateDir(root, ID);
        Path other = privateDir(root, OTHER);
        var dev = development();
        var runtime = RunConfiguration.derive(dev, dev, ID);
        var ownership = Ownership.start(run, RunConfiguration.identifier(run), runtime);
        Path manifest = run.resolve(RunConfiguration.MANIFEST_FILE);
        Path env = run.resolve(RunConfiguration.RUNTIME_FILE);
        expect(Files.getPosixFilePermissions(manifest).equals(RunConfiguration.PRIVATE_FILE), "private manifest");
        expect(Files.getPosixFilePermissions(env).equals(RunConfiguration.PRIVATE_FILE), "private runtime config");
        expect(!ownership.needsCleanup("PostgreSQL"), "no cleanup liability before mutation");
        ownership.record("PostgreSQL", "synthetic-identity");
        expect(Ownership.open(run, ID).needsCleanup("PostgreSQL"), "mutation intent survives reopening");
        expect(Ownership.open(run, ID).runtime().equals(runtime), "runtime properties round trip");
        rejected(() -> Ownership.start(run, ID, runtime));

        Files.copy(manifest, other.resolve(RunConfiguration.MANIFEST_FILE));
        Files.setPosixFilePermissions(other.resolve(RunConfiguration.MANIFEST_FILE), RunConfiguration.PRIVATE_FILE);
        rejected(() -> Ownership.open(other, OTHER));
        ownership.completed("PostgreSQL");
        expect(!Ownership.open(run, ID).needsCleanup("PostgreSQL"), "completion survives reopening");
        Files.writeString(env, "TAMPERED=true");
        rejected(ownership::runtime);
        Path alias = root.resolve("abcdef0123456789");
        Files.createSymbolicLink(alias, run);
        rejected(() -> RunConfiguration.identifier(alias));
    }

    private static void rejectInvalidCliWithoutConnecting(Path root) throws Exception {
        Path missing = root.resolve("0".repeat(16));
        var log = new ByteArrayOutputStream();
        try (var output = new PrintStream(log)) {
            expect(Environment.run(new String[] {"preflight", "unused", "unused", missing.toString()}, output) == 1,
                    "preflight rejects missing run directory");
            Path noOwnership = privateDir(root, "1".repeat(16));
            expect(Environment.run(new String[] {"cleanup", "unused", "unused", noOwnership.toString()}, output) == 0,
                    "cleanup without provisioning leaves services alone");
            expect(!Files.exists(noOwnership.resolve(RunConfiguration.RUNTIME_FILE)), "cleanup writes no credentials");
        }
        expect(log.toString().contains("Run directory"), "safe diagnostic");
    }

    private static Properties development() {
        var properties = new Properties();
        properties.setProperty("APP_ENV", "dev");
        properties.setProperty("DATABASE_URL", "jdbc:postgresql://127.0.0.1:5432/kejian");
        properties.setProperty("DATABASE_USERNAME", "kejian_app");
        properties.setProperty("DATABASE_OWNER_USERNAME", "kejian_owner");
        properties.setProperty("DATABASE_PASSWORD", "synthetic-login-secret");
        properties.setProperty("REDIS_URL", "redis://127.0.0.1:6379/0");
        properties.setProperty("REDIS_NAMESPACE", "keh-cache");
        properties.setProperty("RABBITMQ_HOST", "127.0.0.1");
        properties.setProperty("RABBITMQ_PORT", "5672");
        properties.setProperty("RABBITMQ_MANAGEMENT_URL", "http://127.0.0.1:15672");
        properties.setProperty("RABBITMQ_VHOST", "/kejian");
        properties.setProperty("ELASTICSEARCH_URL", "http://127.0.0.1:9200");
        properties.setProperty("ELASTICSEARCH_INDEX_PREFIX", "rag-chunks-gdev-");
        properties.setProperty("OSS_ENDPOINT", "https://oss-cn-hangzhou.aliyuncs.com");
        properties.setProperty("OSS_REGION", "cn-hangzhou");
        properties.setProperty("OSS_MATERIAL_BUCKET", "materials-dev");
        properties.setProperty("OSS_QA_BUCKET", "qa-dev");
        properties.setProperty("OSS_ACCESS_KEY_ID", "synthetic-oss-id");
        properties.setProperty("OSS_ACCESS_KEY_SECRET", "synthetic-oss-secret");
        properties.setProperty("OSS_PREFIX", "kejian/dev");
        properties.setProperty("DASHSCOPE_API_KEY", "synthetic-model-secret");
        properties.setProperty("DASHSCOPE_GENERAL_MODEL", "qwen-test");
        properties.setProperty("SMTP_PASSWORD", "synthetic-smtp-secret");
        return properties;
    }

    private static Path privateDir(Path root, String id) throws Exception {
        return Files.createDirectory(root.resolve(id), PosixFilePermissions.asFileAttribute(RunConfiguration.PRIVATE_DIRECTORY));
    }

    private static void expect(boolean condition, String label) {
        if (!condition) {
            throw new AssertionError(label);
        }
    }

    private static void rejected(Checked action) throws Exception {
        try {
            action.run();
        } catch (RunConfiguration.ValidationFailure expected) {
            return;
        }
        throw new AssertionError("Expected input rejection");
    }

    @FunctionalInterface
    private interface Checked {
        void run() throws Exception;
    }
}
