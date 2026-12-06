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
    private static final String CONFIRM = "--confirm=";
    private static final String USAGE = "Usage: db init --env-file=<path> --admin-user <login>"
            + " | db migrate|seed|seed-fixtures --env-file=<path>"
            + " | mq provision --env-file=<path>"
            + " | reset --env-file=<path> [--confirm=RESET_DEV|RESET_PROD]" + ExternalCommands.USAGE;

    private Maintenance() {}

    public static void main(String[] args) throws IOException, SQLException {
        System.out.println(run(args, System.getenv()));
    }

    static String run(String[] args, Map<String, String> environment) throws IOException, SQLException {
        if (args.length > 0 && args[0].equals("probe")) {
            return ExternalCommands.run(args, environment);
        }
        if (args.length >= 2 && args[0].equals("reset") && args[1].startsWith(ENV_FILE)
                && !args[1].substring(ENV_FILE.length()).isBlank()) {
            if (args.length == 2) {
                return MaintenanceReset.run(Path.of(args[1].substring(ENV_FILE.length())), environment, null);
            }
            if (args.length == 3 && args[2].startsWith(CONFIRM)) {
                return MaintenanceReset.run(Path.of(args[1].substring(ENV_FILE.length())), environment,
                        args[2].substring(CONFIRM.length()));
            }
        }
        if (args.length < 3) {
            throw new IllegalArgumentException(USAGE);
        }
        if (args[0].equals("mq") && args.length == 3 && args[1].equals("provision")
                && args[2].startsWith(ENV_FILE) && !args[2].substring(ENV_FILE.length()).isBlank()) {
            try {
                var messaging = MessagingSettings.load(Path.of(args[2].substring(ENV_FILE.length())), environment);
                new RabbitMqProvisioner(messaging).provision();
                MessagingProbe.verify(messaging);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("RabbitMQ provisioning was interrupted", exception);
            } catch (java.util.concurrent.TimeoutException exception) {
                throw new IllegalStateException("RabbitMQ provisioning verification timed out", exception);
            }
            return "Provisioned RabbitMQ vhost, publisher, consumer, and permissions";
        }
        if (!args[0].equals("db") || !args[2].startsWith(ENV_FILE)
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
            case "seed" -> seedAsyncState(settings) ? "Initialized async runtime state" : "Async runtime state already exists";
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

    static boolean seedAsyncState(DatabaseSettings settings) {
        String topologyVersion = settings.requiredTopologyVersion();
        var jdbc = new JdbcTemplate(settings.dataSource());
        // A single insert preserves the existing epoch and gate even when two seed commands race.
        return jdbc.update("""
                INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, ?)
                ON CONFLICT (singleton) DO NOTHING
                """, UUID.randomUUID(), topologyVersion) == 1;
    }

    private static boolean seedFixtures(DatabaseSettings settings) {
        settings.requireLocalFixtureDatabase();
        var jdbc = new JdbcTemplate(settings.dataSource());
        return new VectorFixtureStore(jdbc).insertIfAbsent(FIXTURE_ID, List.of(1f, 0f, 0f));
    }
}
