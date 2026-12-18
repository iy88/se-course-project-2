package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.cli.Maintenance;
import io.github.iy88.project2.maintenance.config.DatabaseSettings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import io.github.iy88.project2.account.kernel.AccountPasswordHash;
import io.github.iy88.project2.postgresql.PostgresNotificationChannels;
import io.github.iy88.project2.postgresql.PostgresNotificationListener;
import com.aliyun.sdk.service.oss2.OSSClient;
import io.github.iy88.project2.oss.OssConnection;
import org.mockito.Mockito;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.json.JsonMapper;

class PostgresqlIT {

    @TempDir
    Path directory;

    @Test
    void migratesEmptyDatabaseAndPreservesExistingRowsOnSeedRetry() throws Exception {
        Path file = Path.of(System.getProperty("it.envFile"));
        var settings = DatabaseSettings.load(file, Map.of());
        settings.requireLocalDevelopmentDatabase();

        var jdbc = new JdbcTemplate(settings.dataSource());
        var owner = new JdbcTemplate(settings.ownerDataSource());
        assertEquals(0, owner.queryForObject("""
                SELECT count(*) FROM pg_catalog.pg_tables WHERE schemaname = 'public'
                """, Integer.class), "Use a fresh integration database");
        assertEquals(18, owner.queryForObject("SHOW server_version_num", Integer.class) / 10000);

        var permissionsBeforeAuthenticationFailure = databasePermissions(owner);
        assertThrows(SQLException.class, () -> Maintenance.run(new String[]{"db", "migrate", "--env-file=" + file},
                Map.of("DATABASE_PASSWORD", UUID.randomUUID().toString())));
        assertEquals(permissionsBeforeAuthenticationFailure, databasePermissions(owner));

        assertTrue(execute("migrate", file).matches("Applied migrations: [1-9][0-9]*"));
        assertEquals("Applied migrations: 0", execute("migrate", file));
        assertFalse(jdbc.queryForObject("SELECT has_schema_privilege(current_user, 'public', 'CREATE')",
                Boolean.class));
        assertFalse(jdbc.queryForObject("""
                SELECT has_table_privilege(current_user, 'public.flyway_schema_history', 'SELECT')
                """, Boolean.class));
        assertFlywayFailurePreservesPermissions(file, owner);

        Path production = writeProductionEnv(settings);
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.async_runtime_state", Integer.class));
        assertAsyncRuntimeInitialization(production, jdbc);
        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'OPEN'");
        try (var oss = Mockito.mockStatic(OssConnection.class)) {
            var client = Mockito.mock(OSSClient.class);
            oss.when(() -> OssConnection.open("cn-test", "https://oss-cn-test.aliyuncs.com", "test", "test"))
                    .thenReturn(client);
            assertAccountSetup(production, settings, jdbc);
            assertEquals(15, jdbc.queryForObject("SELECT count(*) FROM public.material_file", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.search_index_attempt", Integer.class));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.model_attempt", Integer.class));
        }
    }

    private void assertAsyncRuntimeInitialization(Path production, JdbcTemplate jdbc) throws Exception {
        var runtimeSettings = DatabaseSettings.load(production, Map.of());
        assertTrue(AsyncRuntimeInitializer.initialize(runtimeSettings));
        UUID epoch = jdbc.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class);
        assertEquals(4, epoch.version());
        assertEquals("OPEN", jdbc.queryForObject("SELECT gate_state FROM public.async_runtime_state", String.class));
        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED'");
        assertFalse(AsyncRuntimeInitializer.initialize(runtimeSettings, "sk03-other"));
        assertEquals(Map.of("gate_state", "FENCED", "recovery_epoch", epoch, "topology_version", "sk03-test"),
                jdbc.queryForMap("SELECT gate_state, recovery_epoch, topology_version FROM public.async_runtime_state"));
    }

    private void assertAccountSetup(Path production, DatabaseSettings settings, JdbcTemplate jdbc) throws Exception {
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
        Path outputDirectory = production.getParent().resolve(".project2");
        Files.writeString(outputDirectory, "not a directory");
        assertThrows(UncheckedIOException.class, () -> runDemoSeed(production));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
        Files.delete(outputDirectory);

        String operator = "operator@example.test";
        var notified = new CountDownLatch(1);
        try (var listener = new PostgresNotificationListener(settings.dataSource(),
                Map.of(PostgresNotificationChannels.ADMIN_INVITATION, notified::countDown))) {
            listener.start();
            assertTrue(listener.awaitReady(Duration.ofSeconds(5)));
            assertEquals("Administrator invitation queued", Maintenance.run(
                    accountInviteArgs(production, " Operator@example.test "), Map.of()));
            assertTrue(notified.await(5, TimeUnit.SECONDS));
        }
        assertEquals("Administrator invitation already pending", Maintenance.run(
                accountInviteArgs(production, operator), Map.of()));
        var invitation = jdbc.queryForMap("""
                SELECT role, invitation_status, inviter_account_id, initial_delivery_queued_at,
                    expires_at - created_at = interval '24 hours' AS full_lifetime
                FROM public.account_invitation WHERE email_normalized = ?
                """, operator);
        assertEquals("ADMIN", invitation.get("role"));
        assertEquals("PENDING", invitation.get("invitation_status"));
        assertNull(invitation.get("inviter_account_id"));
        assertNull(invitation.get("initial_delivery_queued_at"));
        assertEquals(Boolean.TRUE, invitation.get("full_lifetime"));
        assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
        jdbc.update("""
                UPDATE public.account_invitation SET created_at = clock_timestamp() - interval '2 days',
                    expires_at = clock_timestamp() - interval '1 day'
                WHERE email_normalized = ?
                """, operator);
        assertEquals(AccountSetup.AdminInvitationResult.CREATED, AccountSetup.inviteAdministrator(settings, operator));
        assertEquals(List.of("EXPIRED", "PENDING"), jdbc.queryForList("""
                SELECT invitation_status FROM public.account_invitation
                WHERE email_normalized = ? ORDER BY invitation_status
                """, String.class, operator));

        Path local = production.resolveSibling(".env.local-demo");
        Files.writeString(local, Files.readString(production).replace("APP_ENV=prod", "APP_ENV=dev"));
        assertDemoManifest(local, production, jdbc);
        assertEquals(List.of("ADMIN", "STUDENT"), jdbc.queryForList("""
                SELECT role FROM public.account WHERE email_normalized IN (?, ?) ORDER BY role
                """, String.class, "admin@example.test", "student@example.test"));
        assertEquals(AccountSetup.AdminInvitationResult.ALREADY_ACTIVE,
                AccountSetup.inviteAdministrator(settings, "admin@example.test"));
        assertThrows(IllegalArgumentException.class, () -> AccountSetup.inviteAdministrator(
                settings, "student@example.test"));
    }

    private static String[] accountInviteArgs(Path file, String email) {
        return new String[]{"account", "create-admin", "--env-file=" + file, "--email", email};
    }

    private void assertDemoManifest(Path file, Path production, JdbcTemplate jdbc) throws Exception {
        Path output = directory.resolve("run").resolve("credentials");
        String[] args = {"db", "seed", "--env-file=" + file, "--output-dir=" + output};
        assertThrows(IllegalArgumentException.class, () -> Maintenance.run(args,
                Map.of("DATABASE_URL", "jdbc:postgresql://127.0.0.1:1/other")));
        assertFalse(Files.exists(output));
        String result = Maintenance.run(args, Map.of());
        String prefix = "Demo accounts inserted: 15; credential manifest: ";
        assertTrue(result.startsWith(prefix));
        Path manifest = Path.of(result.substring(prefix.length()));
        assertEquals(output, manifest.getParent());
        var accounts = JsonMapper.builder().build().readTree(Files.readString(manifest)).required("accounts");
        assertEquals(15, accounts.size());
        String first = accounts.get(0).required("password").asText();
        String second = accounts.get(1).required("password").asText();
        assertFalse(first.equals(second));
        for (var account : accounts.valueStream().toList()) {
            String email = account.required("email").asText();
            String password = account.required("password").asText();
            assertFalse(result.contains(password));
            assertTrue(AccountPasswordHash.matches(password.toCharArray(), jdbc.queryForObject(
                    "SELECT password_hash FROM public.account WHERE email_normalized = ?", String.class, email)));
        }
        if (Files.getFileStore(manifest).supportsFileAttributeView("posix")) {
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(manifest));
        }
        assertEquals("No new demo accounts; existing credentials unchanged", runDemoSeed(production));
        try (var files = Files.list(manifest.getParent())) {
            assertEquals(List.of(manifest), files.toList());
        }
    }

    private static String runDemoSeed(Path file) throws Exception {
        return Maintenance.run(new String[]{"db", "seed", "--env-file=" + file},
                Map.of());
    }

    private Path writeProductionEnv(DatabaseSettings settings) throws Exception {
        var properties = new Properties();
        properties.setProperty("APP_ENV", "prod");
        properties.setProperty("RABBITMQ_TOPOLOGY_VERSION", "sk03-test");
        properties.setProperty("DATABASE_URL", settings.url());
        properties.setProperty("DATABASE_USERNAME", settings.username());
        properties.setProperty("DATABASE_PASSWORD", settings.password());
        properties.setProperty("OSS_MATERIAL_BUCKET", "test-material");
        properties.setProperty("OSS_QA_BUCKET", "test-qa");
        properties.setProperty("OSS_PREFIX", "test/demo");
        properties.setProperty("OSS_REGION", "cn-test");
        properties.setProperty("OSS_ENDPOINT", "https://oss-cn-test.aliyuncs.com");
        properties.setProperty("OSS_ACCESS_KEY_ID", "test");
        properties.setProperty("OSS_ACCESS_KEY_SECRET", "test");
        Path file = directory.resolve(".env.maintenance");
        try (var writer = Files.newBufferedWriter(file)) {
            properties.store(writer, null);
        }
        return file;
    }

    private void assertFlywayFailurePreservesPermissions(Path file, JdbcTemplate owner) {
        owner.execute("GRANT CREATE ON SCHEMA public TO PUBLIC");
        String permissions = databasePermissions(owner);
        owner.update("UPDATE public.flyway_schema_history SET checksum = checksum + 1 WHERE checksum IS NOT NULL");
        try {
            assertThrows(FlywayValidateException.class, () -> execute("migrate", file));
            assertEquals(permissions, databasePermissions(owner));
        } finally {
            owner.update("UPDATE public.flyway_schema_history SET checksum = checksum - 1 WHERE checksum IS NOT NULL");
            owner.execute("REVOKE CREATE ON SCHEMA public FROM PUBLIC");
        }
    }

    private String databasePermissions(JdbcTemplate owner) {
        return owner.queryForObject("""
                SELECT json_build_array(datacl, nspacl)::text
                FROM pg_database
                CROSS JOIN pg_namespace
                WHERE datname = current_database() AND nspname = 'public'
                """, String.class);
    }

    private String execute(String command, Path file) throws Exception {
        return Maintenance.run(new String[]{"db", command, "--env-file=" + file}, Map.of());
    }
}
