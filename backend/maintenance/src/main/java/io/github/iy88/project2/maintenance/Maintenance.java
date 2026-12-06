package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.iy88.project2.postgresql.VectorFixtureStore;
import org.flywaydb.core.Flyway;
import org.springframework.jdbc.core.JdbcTemplate;

public final class Maintenance {

    static final UUID FIXTURE_ID = UUID.fromString("00000000-0000-4000-8000-000000000002");

    private Maintenance() {}

    public static void main(String[] args) throws IOException {
        System.out.println(run(args, System.getenv()));
    }

    static String run(String[] args, Map<String, String> environment) throws IOException {
        if (args.length != 3 || !args[0].equals("db") || !args[2].startsWith("--env-file=")) {
            throw new IllegalArgumentException("Usage: db migrate|seed --env-file=<path>");
        }
        var settings = DatabaseSettings.load(Path.of(args[2].substring("--env-file=".length())), environment);
        return switch (args[1]) {
            case "migrate" -> "Applied migrations: " + migrate(settings);
            case "seed" -> seed(settings) ? "Inserted SK-02 fixture" : "SK-02 fixture already exists";
            default -> throw new IllegalArgumentException("Usage: db migrate|seed --env-file=<path>");
        };
    }

    private static int migrate(DatabaseSettings settings) {
        return Flyway.configure().dataSource(settings.dataSource()).load().migrate().migrationsExecuted;
    }

    private static boolean seed(DatabaseSettings settings) {
        settings.requireLocalFixtureDatabase();
        var jdbc = new JdbcTemplate(settings.dataSource());
        return new VectorFixtureStore(jdbc).insertIfAbsent(FIXTURE_ID, List.of(1f, 0f, 0f));
    }
}
