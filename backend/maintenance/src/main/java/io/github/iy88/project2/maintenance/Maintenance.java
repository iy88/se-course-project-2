package io.github.iy88.project2.maintenance;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class Maintenance {

    private static final String ENV_FILE = "--env-file=";
    private static final String CONFIRM = "--confirm=";
    private static final String USAGE = "Usage: db init --env-file=<path> --admin-user <login>"
            + " | db migrate|seed --env-file=<path>"
            + " | account create-admin --env-file=<path> --email <email> --display-name <name>"
            + " | mq init|provision --env-file=<path> --admin-user <login>"
            + " | es init --env-file=<path> --admin-user <login>"
            + " | reset --env-file=<path> --rabbitmq-admin-user <login>"
            + " --elasticsearch-admin-user <login> [--confirm=<preview-token>]";

    private Maintenance() {}

    public static void main(String[] args) throws IOException, SQLException {
        System.out.println(run(args, System.getenv()));
    }

    static String run(String[] args, Map<String, String> environment) throws IOException, SQLException {
        if (args.length > 0 && args[0].equals("account")) {
            return runAccount(args, environment);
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
        if (init ? args.length != 5 || !args[3].equals("--admin-user") || args[4].isBlank()
                : args.length != 3) {
            throw new IllegalArgumentException(USAGE);
        }
        Path file = envPath(args[2]);
        var settings = DatabaseSettings.load(file, environment);
        return switch (args[1]) {
            case "init" -> initializeDatabase(settings, args[4], environment.get("POSTGRES_INIT_ADMIN_PASSWORD"));
            case "migrate" -> "Applied migrations: " + new PostgresMaintenance(settings).migrate();
            case "seed" -> AccountSetup.seedDemo(settings, file);
            default -> throw new IllegalArgumentException(USAGE);
        };
    }

    private static String initializeDatabase(DatabaseSettings settings, String admin, String injectedPassword)
            throws IOException, SQLException {
        var postgres = new PostgresMaintenance(settings);
        if (postgres.isInitialized()) {
            return "Database already initialized; skipped initialization and migrations";
        }
        if (injectedPassword == null) {
            return withAdminPassword("PostgreSQL",
                    password -> "Applied migrations: " + postgres.initialize(admin, password));
        }
        if (injectedPassword.isBlank()) {
            throw new IllegalArgumentException("POSTGRES_INIT_ADMIN_PASSWORD must not be blank");
        }
        char[] password = injectedPassword.toCharArray();
        try {
            return "Applied migrations: " + postgres.initialize(admin, password);
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static String runAccount(String[] args, Map<String, String> environment) throws IOException {
        if (args.length != 7 || !args[1].equals("create-admin")
                || !args[3].equals("--email") || !args[5].equals("--display-name")) {
            throw new IllegalArgumentException(USAGE);
        }
        var settings = DatabaseSettings.load(envPath(args[2]), environment);
        var console = System.console();
        if (console == null || !console.isTerminal()) {
            throw new IllegalStateException("A terminal is required to enter the administrator password");
        }
        char[] password = console.readPassword("Administrator login password: ");
        char[] confirmation = null;
        try {
            AccountSetup.requirePassword(password);
            confirmation = console.readPassword("Confirm administrator login password: ");
            if (!Arrays.equals(password, confirmation)) {
                throw new IllegalArgumentException("Administrator passwords do not match");
            }
            return AccountSetup.createAdministrator(settings, args[4], args[6], password)
                    ? "Created administrator" : "Administrator already exists; credentials unchanged";
        } finally {
            if (password != null) {
                Arrays.fill(password, '\0');
            }
            if (confirmation != null) {
                Arrays.fill(confirmation, '\0');
            }
        }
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
}
