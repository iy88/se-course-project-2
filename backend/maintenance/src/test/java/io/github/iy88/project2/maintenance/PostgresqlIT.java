package io.github.iy88.project2.maintenance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.iy88.project2.postgresql.VectorFixtureStore;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class PostgresqlIT {

    @Test
    void migratesEmptyDatabaseAndPreservesExistingRowsOnSeedRetry() throws Exception {
        Path file = Path.of(System.getProperty("it.envFile"));
        var settings = DatabaseSettings.load(file, Map.of());
        assertEquals("test", settings.environment());
        settings.requireLocalFixtureDatabase();

        var jdbc = new JdbcTemplate(settings.dataSource());
        assertEquals(0, jdbc.queryForObject("""
                SELECT count(*) FROM pg_catalog.pg_tables WHERE schemaname = 'public'
                """, Integer.class), "Use a fresh integration database");
        assertEquals(18, jdbc.queryForObject("SHOW server_version_num", Integer.class) / 10000);

        assertTrue(execute("migrate", file).matches("Applied migrations: [1-9][0-9]*"));
        assertEquals("Applied migrations: 0", execute("migrate", file));
        var vectors = new VectorFixtureStore(jdbc);
        UUID missing = UUID.randomUUID();
        assertTrue(vectors.find(missing).isEmpty());
        assertTrue(vectors.distance(missing, List.of(0f, 0f, 0f)).isEmpty());

        assertEquals("Inserted SK-02 fixture", execute("seed", file));
        var fixtureId = Maintenance.FIXTURE_ID;
        assertEquals(List.of(1f, 0f, 0f), vectors.find(fixtureId).orElseThrow());
        assertEquals(5d, vectors.distance(fixtureId, List.of(4f, 4f, 0f)).orElseThrow(), 0.000001);

        jdbc.update("UPDATE sk02_vector_fixture SET embedding = CAST(? AS vector) WHERE id = ?", "[2,0,0]", fixtureId);
        assertEquals("SK-02 fixture already exists", execute("seed", file));
        assertFalse(vectors.insertIfAbsent(fixtureId, List.of(4f, 4f, 4f)));
        assertEquals(List.of(2f, 0f, 0f), vectors.find(fixtureId).orElseThrow());
    }

    private String execute(String command, Path file) throws Exception {
        return Maintenance.run(new String[]{"db", command, "--env-file=" + file}, Map.of());
    }
}
