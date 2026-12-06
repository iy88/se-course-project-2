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
            + " | mq init|provision --env-file=<path> --admin-user <login>"
            + " | es init --env-file=<path> --admin-user <login>"
            + " | reset --env-file=<path> --rabbitmq-admin-user <login>"
            + " --elasticsearch-admin-user <login> [--confirm=<preview-token>]" + ExternalCommands.USAGE;

    private Maintenance() {}

    public static void main(String[] args) throws IOException, SQLException {
        System.out.println(run(args, System.getenv()));
    }

    static String run(String[] args, Map<String, String> environment) throws IOException, SQLException {
        if (args.length > 0 && args[0].equals("probe")) {
            return ExternalCommands.run(args, environment);
        }
        if (args.length > 0 && args[0].equals("reset")) {
            return runReset(args, environment);
        }
        if (args.length >= 2 && "mq".equals(args[0]) && List.of("init", "provision").contains(args[1])) {
            String admin = adminUser(args);
            return withAdminPassword("RabbitMQ", password -> provisionMessaging(envPath(args[2]), environment,
                    admin, new String(password)));
        }
        if (args.length >= 2 && "es".equals(args[0]) && "init".equals(args[1])) {
            String admin = adminUser(args);
            var settings = ElasticsearchProvisioner.Settings.load(envPath(args[2]), environment);
            return withAdminPassword("Elasticsearch", password -> {
                new ElasticsearchProvisioner(settings).initialize(admin, new String(password));
                return "Initialized Elasticsearch runtime account";
            });
        }
        return runDatabase(args, environment);
    }

    private static String adminUser(String[] args) {
        if (args.length != 5 || !"--admin-user".equals(args[3]) || args[4].isBlank()) {
            throw new IllegalArgumentException(USAGE);
        }
        return args[4];
    }

    private static String runReset(String[] args, Map<String, String> environment)
            throws IOException, SQLException {
        if (args.length < 6 || args.length > 7 || !"--rabbitmq-admin-user".equals(args[2]) || args[3].isBlank()
                || !"--elasticsearch-admin-user".equals(args[4]) || args[5].isBlank()
                || (args.length == 7 && (!args[6].startsWith(CONFIRM) || args[6].length() == CONFIRM.length()))) {
            throw new IllegalArgumentException(USAGE);
        }
        Path file = envPath(args[1]);
        String confirmation = args.length == 7 ? args[6].substring(CONFIRM.length()) : null;
        return withAdminPassword("RabbitMQ", rabbitPassword ->
                withAdminPassword("Elasticsearch", searchPassword -> MaintenanceReset.run(file, environment,
                        confirmation, args[3], new String(rabbitPassword), args[5], new String(searchPassword))));
    }

    private static String provisionMessaging(Path file, Map<String, String> environment, String admin,
            String password) throws IOException {
        try {
            var messaging = MessagingSettings.load(file, environment, admin, password);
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

    private static String runDatabase(String[] args, Map<String, String> environment)
            throws IOException, SQLException {
        if (args.length < 3 || !args[0].equals("db")) {
            throw new IllegalArgumentException(USAGE);
        }
        boolean init = args[1].equals("init");
        if (init ? args.length != 5 || !args[3].equals("--admin-user") || args[4].isBlank() : args.length != 3) {
            throw new IllegalArgumentException(USAGE);
        }
        var settings = DatabaseSettings.load(envPath(args[2]), environment);
        return switch (args[1]) {
            case "init" -> withAdminPassword("PostgreSQL", password ->
                    "Applied migrations: " + new PostgresMaintenance(settings).initialize(args[4], password));
            case "migrate" -> "Applied migrations: " + new PostgresMaintenance(settings).migrate();
            case "seed" -> seedAsyncState(settings) ? "Initialized async runtime state" : "Async runtime state already exists";
            case "seed-fixtures" -> seedFixtures(settings) ? "Inserted SK-02 fixture" : "SK-02 fixture already exists";
            default -> throw new IllegalArgumentException(USAGE);
        };
    }

    private static Path envPath(String argument) {
        if (!argument.startsWith(ENV_FILE) || argument.substring(ENV_FILE.length()).isBlank()) {
            throw new IllegalArgumentException(USAGE);
        }
        return Path.of(argument.substring(ENV_FILE.length()));
    }

    @FunctionalInterface
    private interface AdministratorOperation {
        String run(char[] password) throws IOException, SQLException;
    }

    private static String withAdminPassword(String service, AdministratorOperation operation)
            throws IOException, SQLException {
        var console = System.console();
        if (console == null || !console.isTerminal()) {
            throw new IllegalStateException("A terminal is required to enter the " + service + " administrator password");
        }
        char[] password = console.readPassword("%s administrator password: ", service);
        if (password == null || password.length == 0) {
            throw new IllegalArgumentException(service + " administrator password is required");
        }
        try {
            return operation.run(password);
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
