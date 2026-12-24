package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.cli.Maintenance;
import io.github.iy88.project2.maintenance.config.DatabaseSettings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;

import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;

@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class PostgresqlInitIT {

    @TempDir
    Path directory;

    @Test
    void initializesMissingDatabaseAndTakesOverDatabaseWithoutPublicConnect() throws Exception {
        var adminSettings = DatabaseSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")), Map.of());
        adminSettings.requireLocalDevelopmentDatabase();
        var adminSource = adminSettings.dataSource();
        assertEquals("postgres", adminSource.getDatabaseName(), "Use the PostgreSQL maintenance database");

        String suffix = UUID.randomUUID().toString().replace("-", "");
        String fresh = "sk02_init_" + suffix;
        String existing = "sk02_locked_" + suffix;
        String app = "sk02_app_" + suffix;
        String owner = "sk02_owner_" + suffix;
        String appPassword = UUID.randomUUID().toString();
        String ownerPassword = UUID.randomUUID().toString();
        var admin = new JdbcTemplate(adminSource);
        char[] adminPassword = adminSettings.password().toCharArray();

        try {
            var freshSettings = target(adminSettings, fresh, app, appPassword, owner, ownerPassword);
            var initializer = new PostgresMaintenance(freshSettings);
            assertTrue(initializer.initialize(adminSettings.username(), adminPassword) > 0);
            initializer.checkResetAdministrator(adminSettings.username(), adminPassword);
            assertThrows(IllegalArgumentException.class,
                    () -> initializer.checkResetAdministrator(owner, ownerPassword.toCharArray()));
            assertThrows(SQLException.class,
                    () -> initializer.checkResetAdministrator(adminSettings.username(), UUID.randomUUID()
                            .toString().toCharArray()));
            var jdbc = new JdbcTemplate(freshSettings.dataSource());
            assertTrue(jdbc.queryForObject("""
                    SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'vector')
                    """, Boolean.class));
            assertTrue(jdbc.queryForObject(
                    "SELECT to_regclass('public.async_runtime_state') IS NOT NULL", Boolean.class));
            assertEquals(admin.queryForObject("SELECT system_identifier::text FROM pg_control_system()", String.class),
                    jdbc.queryForObject("SELECT public.recovery_system_id()", String.class));
            assertTrue(jdbc.queryForObject("SELECT pg_walfile_name(pg_current_wal_flush_lsn()) IS NOT NULL",
                    Boolean.class));
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.account", Integer.class));
            assertEquals(List.of("account_status", "teacher_qualification_status"), jdbc.queryForList("""
                    SELECT column_name
                    FROM information_schema.columns
                    WHERE table_schema = 'public' AND table_name = 'account' AND column_name LIKE '%status'
                    ORDER BY column_name
                    """, String.class));
            checkTimelinePermissions(new JdbcTemplate(freshSettings.ownerDataSource()), app);
            UUID epoch = jdbc.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class);
            assertEquals(4, epoch.version());
            assertEquals("OPEN", jdbc.queryForObject("SELECT gate_state FROM public.async_runtime_state", String.class));
            jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED'");
            assertTrue(initializer.isInitialized());
            assertEquals(0, initializer.initialize("unused-admin", new char[0]));
            assertInitSkipsFlyway(freshSettings, initializer);
            assertEquals(Map.of("gate_state", "FENCED", "recovery_epoch", epoch, "topology_version", "sk03-init-test"),
                    jdbc.queryForMap("SELECT gate_state, recovery_epoch, topology_version FROM public.async_runtime_state"));

            var legacy = new JdbcTemplate(freshSettings.ownerDataSource());
            legacy.execute("CREATE SCHEMA obsolete");
            legacy.update("UPDATE public.flyway_schema_history SET checksum = checksum + 1 WHERE checksum IS NOT NULL");
            // Repeated previews must observe the previous validation connections as closed.
            for (int preview = 0; preview < 5; preview++) {
                initializer.checkResetAdministrator(adminSettings.username(), adminPassword);
            }
            try (var session = freshSettings.ownerDataSource().getConnection()) {
                assertTrue(session.isValid(1));
                assertThrows(IllegalStateException.class, initializer::resetData);
            }
            assertThrows(FlywayValidateException.class, initializer::migrate);
            assertTrue(initializer.resetData() > 0);
            assertFalse(initializer.isInitialized());
            assertTrue(legacy.queryForObject("SELECT to_regnamespace('obsolete') IS NULL", Boolean.class));
            assertEquals(0, initializer.migrate());
            assertEquals(0, jdbc.queryForObject("SELECT count(*) FROM public.async_runtime_state", Integer.class));
            assertTrue(AsyncRuntimeInitializer.initialize(freshSettings));
            initializer.completeReset();
            assertTrue(initializer.isInitialized());
            assertFalse(epoch.equals(jdbc.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state", UUID.class)));
            assertThrows(IllegalStateException.class, initializer::resetData);
            admin.execute("DROP DATABASE " + fresh);
            initializer.checkResetAdministrator(adminSettings.username(), adminPassword);
            assertTrue(initializer.resetData() > 0);
            assertTrue(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'vector')",
                    Boolean.class));

            // The generated names contain only fixed ASCII prefixes and UUID hex digits.
            admin.execute("CREATE DATABASE " + existing + " OWNER " + owner);
            admin.execute("REVOKE CONNECT ON DATABASE " + existing + " FROM PUBLIC");
            var locked = target(adminSettings, existing, app, appPassword, owner, ownerPassword);
            assertFalse(canConnect(admin, app, existing));

            var wrongPassword = target(adminSettings, existing, app, UUID.randomUUID().toString(),
                    owner, ownerPassword);
            assertThrows(SQLException.class,
                    () -> new PostgresMaintenance(wrongPassword).initialize(adminSettings.username(), adminPassword));
            assertFalse(canConnect(admin, app, existing));

            assertTrue(new PostgresMaintenance(locked).initialize(adminSettings.username(), adminPassword) > 0);
            assertTrue(canConnect(admin, app, existing));
            assertEquals(0, new PostgresMaintenance(locked).initialize(adminSettings.username(), adminPassword));
        } finally {
            Arrays.fill(adminPassword, '\0');
            admin.execute("DROP DATABASE IF EXISTS " + existing);
            admin.execute("DROP DATABASE IF EXISTS " + fresh);
            admin.execute("DROP ROLE IF EXISTS " + app + ", " + owner);
        }
    }

    private void assertInitSkipsFlyway(DatabaseSettings settings, PostgresMaintenance initializer) throws Exception {
        var owner = new JdbcTemplate(settings.ownerDataSource());
        var application = new JdbcTemplate(settings.dataSource());
        assertFalse(application.queryForObject("""
                SELECT has_schema_privilege(current_user, 'project2_maintenance', 'USAGE')
                """, Boolean.class));

        Path file = directory.resolve(".env.initialized");
        var values = new Properties();
        values.setProperty("APP_ENV", "dev");
        values.setProperty("DATABASE_URL", settings.url());
        values.setProperty("DATABASE_USERNAME", settings.username());
        values.setProperty("DATABASE_PASSWORD", settings.password());
        values.setProperty("DATABASE_OWNER_USERNAME", settings.owner());
        values.setProperty("DATABASE_OWNER_PASSWORD", settings.ownerPassword());
        try (var writer = Files.newBufferedWriter(file)) {
            values.store(writer, null);
        }

        application.update("UPDATE public.async_runtime_state SET gate_state = 'OPEN'");
        RedriveChecks.verify(file, application, owner);
        application.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED'");
        owner.update("UPDATE public.flyway_schema_history SET checksum = checksum + 1 WHERE checksum IS NOT NULL");
        try {
            assertEquals("Database already initialized; skipped initialization and migrations",
                    Maintenance.run(new String[]{"db", "init", "--env-file=" + file, "--admin-user", "unused-admin"},
                            Map.of()));
            assertEquals("Database already initialized; skipped initialization and migrations",
                    Maintenance.run(new String[]{"db", "init", "--env-file=" + file, "--interactive"}, Map.of()));
            assertThrows(FlywayValidateException.class, initializer::migrate);
        } finally {
            owner.update("UPDATE public.flyway_schema_history SET checksum = checksum - 1 WHERE checksum IS NOT NULL");
        }
    }

    private static DatabaseSettings target(DatabaseSettings admin, String database, String app, String appPassword,
            String owner, String ownerPassword) {
        var source = admin.dataSource();
        source.setDatabaseName(database);
        return new DatabaseSettings(source.getUrl(), app, appPassword, "dev", owner, ownerPassword,
                "sk03-init-test", java.time.Duration.ofDays(1));
    }

    private static boolean canConnect(JdbcTemplate admin, String user, String database) {
        return Boolean.TRUE.equals(admin.queryForObject(
                "SELECT has_database_privilege(?, ?, 'CONNECT')", Boolean.class, user, database));
    }

    private static void checkTimelinePermissions(JdbcTemplate ownerJdbc, String app) {
        assertTrue(ownerJdbc.queryForObject("""
                SELECT has_function_privilege(current_user, 'project2_maintenance.timeline_history()', 'EXECUTE')
                AND NOT has_function_privilege(?, 'project2_maintenance.timeline_history()', 'EXECUTE')
                AND NOT pg_has_role(current_user, 'pg_read_server_files', 'MEMBER')
                """, Boolean.class, app));
    }
}
