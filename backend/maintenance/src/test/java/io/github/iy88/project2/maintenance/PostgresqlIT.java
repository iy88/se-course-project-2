package io.github.iy88.project2.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

import io.github.iy88.project2.postgresql.VectorFixtureStore;
import org.flywaydb.core.api.exception.FlywayValidateException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

class PostgresqlIT {

    @TempDir
    Path directory;

    @Test
    void migratesEmptyDatabaseAndPreservesExistingRowsOnSeedRetry() throws Exception {
        Path file = Path.of(System.getProperty("it.envFile"));
        var settings = DatabaseSettings.load(file, Map.of());
        settings.requireLocalFixtureDatabase();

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

        var vectors = new VectorFixtureStore(jdbc);
        UUID missing = UUID.randomUUID();
        assertTrue(vectors.find(missing).isEmpty());
        assertTrue(vectors.distance(missing, List.of(0f, 0f, 0f)).isEmpty());

        var fixtureId = Maintenance.FIXTURE_ID;
        Path production = writeProductionEnv(settings);
        assertEquals("No production seed data in SK-02", execute("seed", production));
        assertTrue(vectors.find(fixtureId).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> execute("seed-fixtures", production));
        assertTrue(vectors.find(fixtureId).isEmpty());

        assertEquals("Inserted SK-02 fixture", execute("seed-fixtures", file));
        assertEquals(List.of(1f, 0f, 0f), vectors.find(fixtureId).orElseThrow());
        assertEquals(5d, vectors.distance(fixtureId, List.of(4f, 4f, 0f)).orElseThrow(), 0.000001);

        jdbc.update("UPDATE sk02_vector_fixture SET embedding = CAST(? AS vector) WHERE id = ?", "[2,0,0]", fixtureId);
        assertEquals("SK-02 fixture already exists", execute("seed-fixtures", file));
        assertFalse(vectors.insertIfAbsent(fixtureId, List.of(4f, 4f, 4f)));
        assertEquals(List.of(2f, 0f, 0f), vectors.find(fixtureId).orElseThrow());
        assertConcurrentInsert(settings.dataSource(), jdbc, vectors);
    }

    private Path writeProductionEnv(DatabaseSettings settings) throws Exception {
        var properties = new Properties();
        properties.setProperty("PROJECT2_ENV", "prod");
        properties.setProperty("DATABASE_URL", settings.url());
        properties.setProperty("DATABASE_USERNAME", settings.username());
        properties.setProperty("DATABASE_PASSWORD", settings.password());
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

    private void assertConcurrentInsert(DataSource source, JdbcTemplate jdbc, VectorFixtureStore vectors)
            throws Exception {
        var id = UUID.randomUUID();
        var firstVector = List.of(1f, 2f, 3f);
        var secondVector = List.of(4f, 5f, 6f);
        var start = new CyclicBarrier(2);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> insertConcurrently(source, start, id, firstVector));
            var second = executor.submit(() -> insertConcurrently(source, start, id, secondVector));
            boolean firstWon = first.get(15, TimeUnit.SECONDS);
            boolean secondWon = second.get(15, TimeUnit.SECONDS);
            assertTrue(firstWon ^ secondWon, "Exactly one writer must insert the vector");
            assertEquals(firstWon ? firstVector : secondVector, vectors.find(id).orElseThrow());
            assertEquals(1, jdbc.queryForObject("SELECT count(*) FROM sk02_vector_fixture WHERE id = ?",
                    Integer.class, id));
        }
    }

    private boolean insertConcurrently(DataSource source, CyclicBarrier start, UUID id, List<Float> vector)
            throws Exception {
        try (var connection = source.getConnection()) {
            var jdbc = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
            jdbc.setQueryTimeout(5);
            start.await(5, TimeUnit.SECONDS);
            return new VectorFixtureStore(jdbc).insertIfAbsent(id, vector);
        }
    }

    private String execute(String command, Path file) throws Exception {
        return Maintenance.run(new String[]{"db", command, "--env-file=" + file}, Map.of());
    }
}
