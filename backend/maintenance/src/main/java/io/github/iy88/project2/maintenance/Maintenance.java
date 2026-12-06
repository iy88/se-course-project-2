package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import io.github.iy88.project2.postgresql.VectorFixtureStore;
import org.springframework.jdbc.core.JdbcTemplate;

public final class Maintenance {

    static final UUID FIXTURE_ID = UUID.fromString("00000000-0000-4000-8000-000000000002");

    private static final String ENV_FILE = "--env-file=";
    private static final String USAGE = "Usage: db init --env-file=<path> --admin-user <login>"
            + " | db migrate|seed|seed-fixtures --env-file=<path>";

    private Maintenance() {}

    public static void main(String[] args) throws IOException, SQLException {
        System.out.println(run(args, System.getenv()));
    }

    static String run(String[] args, Map<String, String> environment) throws IOException, SQLException {
        if (args.length < 3 || !args[0].equals("db") || !args[2].startsWith(ENV_FILE)
                || args[2].substring(ENV_FILE.length()).isBlank()) {
            throw new IllegalArgumentException(USAGE);
        }
        boolean init = args[1].equals("init");
        if (init ? args.length != 5 || !args[3].equals("--admin-user") || args[4].isBlank() : args.length != 3) {
            throw new IllegalArgumentException(USAGE);
        }
        var settings = DatabaseSettings.load(Path.of(args[2].substring(ENV_FILE.length())), environment);
        return switch (args[1]) {
            case "init" -> "Applied migrations: " + init(new PostgresMaintenance(settings), args[4]);
            case "migrate" -> "Applied migrations: " + new PostgresMaintenance(settings).migrate();
            case "seed" -> "No production seed data in SK-02";
            case "seed-fixtures" -> seedFixtures(settings) ? "Inserted SK-02 fixture" : "SK-02 fixture already exists";
            default -> throw new IllegalArgumentException(USAGE);
        };
    }

    private static int init(PostgresMaintenance postgres, String admin) throws SQLException {
        var console = System.console();
        if (console == null || !console.isTerminal()) {
            throw new IllegalStateException("A terminal is required to enter the PostgreSQL administrator password");
        }
        char[] password = console.readPassword("PostgreSQL administrator password: ");
        if (password == null || password.length == 0) {
            throw new IllegalArgumentException("PostgreSQL administrator password is required");
        }
        try {
            return postgres.initialize(admin, password);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static boolean seedFixtures(DatabaseSettings settings) {
        settings.requireLocalFixtureDatabase();
        var jdbc = new JdbcTemplate(settings.dataSource());
        return new VectorFixtureStore(jdbc).insertIfAbsent(FIXTURE_ID, List.of(1f, 0f, 0f));
    }
}
