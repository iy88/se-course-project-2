package io.github.iy88.project2.maintenance.cli;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.config.ExternalSettings;
import io.github.iy88.project2.maintenance.config.MessagingSettings;
import io.github.iy88.project2.maintenance.database.AccountSetup;
import io.github.iy88.project2.maintenance.database.DemoSeed;
import io.github.iy88.project2.maintenance.database.PostgresMaintenance;
import io.github.iy88.project2.maintenance.messaging.MessagingProbe;
import io.github.iy88.project2.maintenance.messaging.RabbitMqProvisioner;
import io.github.iy88.project2.maintenance.reset.MaintenanceReset;
import io.github.iy88.project2.maintenance.search.ElasticsearchProvisioner;
import io.github.iy88.project2.maintenance.search.IndexCleanupRedrive;
import java.io.Console;
import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class Maintenance {

    private static final String ENV_FILE = "--env-file=";
    private static final String OUTPUT_DIR = "--output-dir=";
    private static final String OSS_MODE = "--oss-mode=";
    private static final String CONFIRM = "--confirm=";
    private static final String INTERACTIVE = "--interactive";
    private static final String INIT_ADMIN = " (--interactive | --admin-user <login>)";
    private static final String USAGE = "Usage: db init --env-file=<path>" + INIT_ADMIN
            + " | recovery <command> --env-file=<maintenance> --runtime-file=<runtime> --app-jar=<jar>"
            + " | task redrive --env-file=<path> SEARCH_INDEX_CLEANUP <scope> <failed-attempt> <recovery-epoch>"
            + " --operator <name> --reason <reason>"
            + " | db migrate --env-file=<path> | db seed --env-file=<path> [--output-dir=<path>]"
            + " | account create-admin --env-file=<path> --email <email>"
            + " | mq init|provision --env-file=<path>" + INIT_ADMIN
            + " | es init --env-file=<path>" + INIT_ADMIN
            + " | reset --env-file=<path> --oss-mode=prefix|bucket --postgres-admin-user <login> --rabbitmq-admin-user <login>"
            + " --elasticsearch-admin-user <login> [--interactive | --confirm=<preview-token>]"
            + " | reset --env-file=<path> --oss-mode=prefix|bucket --interactive";

    private Maintenance() {}

    public static void main(String[] args) throws IOException, SQLException {
        System.out.println(run(args, System.getenv()));
    }

    public static String run(String[] args, Map<String, String> environment) throws IOException, SQLException {
        if (args.length > 0 && args[0].equals("recovery")) {
            return recovery(args);
        }
        if (args.length > 0 && args[0].equals("task")) {
            return redrive(args, environment);
        }
        if (args.length > 0 && args[0].equals("account")) {
            return runAccount(args, environment);
        }
        if (args.length > 0 && args[0].equals("reset")) {
            return runReset(args, environment);
        }
        if (args.length >= 2 && "mq".equals(args[0]) && List.of("init", "provision").contains(args[1])) {
            String configured = initAdministrator(args);
            Path file = envPath(args[2]);
            return withAdministrator("RabbitMQ", configured, (admin, password) ->
                    provisionMessaging(file, environment, admin, new String(password)));
        }
        if (args.length >= 2 && "es".equals(args[0])) {
            return runSearch(args, environment);
        }
        return runDatabase(args, environment);
    }

    private static String recovery(String[] args) throws IOException {
        if (args.length != 5 || !args[1].matches("(checkpoint|reconcile|fence|replay-open):[0-9A-Fa-f:/-]+")
                || !args[3].startsWith("--runtime-file=") || !args[4].startsWith("--app-jar=")) {
            throw new IllegalArgumentException(USAGE);
        }
        Path owner = envPath(args[2]);
        Path runtime = Path.of(args[3].substring("--runtime-file=".length()));
        Path jar = Path.of(args[4].substring("--app-jar=".length()));
        if (!java.nio.file.Files.isRegularFile(jar) || !java.nio.file.Files.isRegularFile(runtime)
                || !java.nio.file.Files.isRegularFile(owner)) {
            throw new IllegalArgumentException(USAGE);
        }
        // The matching application artifact owns the domain services. No credentials on the command line.
        var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-jar", jar.toAbsolutePath().toString(), ENV_FILE + runtime.toAbsolutePath(),
                "--recovery-owner-file=" + owner.toAbsolutePath(), "--recovery=" + args[1]).inheritIO();
        process.environment().put("APP_ROLE", "api");
        var child = process.start();
        try {
            if (child.waitFor() != 0) {
                throw new IllegalStateException("Recovery command failed. Check the gate and proof before retrying.");
            }
        } catch (InterruptedException interrupted) {
            child.destroy();
            Thread.currentThread().interrupt();
            throw new IOException("Recovery interrupted", interrupted);
        }
        return "Recovery command completed";
    }

    private static String redrive(String[] args, Map<String, String> environment) throws IOException, SQLException {
        if (args.length != 11 || !"redrive".equals(args[1]) || !"SEARCH_INDEX_CLEANUP".equals(args[3])
                || !"--operator".equals(args[7]) || !"--reason".equals(args[9])) {
            throw new IllegalArgumentException(USAGE);
        }
        var settings = DatabaseSettings.load(envPath(args[2]), environment);
        long next = IndexCleanupRedrive.request(settings, args[4], Long.parseLong(args[5]), UUID.fromString(args[6]),
                args[8], args[10]);
        return "Queued SEARCH_INDEX_CLEANUP attempt " + next;
    }

    private static String runSearch(String[] args, Map<String, String> environment)
            throws IOException, SQLException {
        if ("init".equals(args[1])) {
            String configured = initAdministrator(args);
            var settings = ElasticsearchProvisioner.Settings.load(envPath(args[2]), environment);
            return withAdministrator("Elasticsearch", configured, (admin, password) -> {
                new ElasticsearchProvisioner(settings).initialize(admin, new String(password));
                return "Initialized Elasticsearch runtime account";
            });
        }
        throw new IllegalArgumentException(USAGE);
    }

    private static String initAdministrator(String[] args) {
        if (args.length == 4 && INTERACTIVE.equals(args[3])) {
            return null;
        }
        if (args.length != 5 || !"--admin-user".equals(args[3]) || args[4].isBlank()) {
            throw new IllegalArgumentException(USAGE);
        }
        return args[4];
    }

    private static String runReset(String[] args, Map<String, String> environment)
            throws IOException, SQLException {
        if (args.length < 4 || !args[2].startsWith(OSS_MODE)) {
            throw new IllegalArgumentException(USAGE);
        }
        var ossMode = switch (args[2].substring(OSS_MODE.length())) {
            case "prefix" -> MaintenanceReset.OssMode.PREFIX;
            case "bucket" -> MaintenanceReset.OssMode.BUCKET;
            default -> throw new IllegalArgumentException("--oss-mode must be prefix or bucket");
        };
        if (args.length == 4 && INTERACTIVE.equals(args[3])) {
            return resetWithAdministrators(envPath(args[1]), environment, ossMode, interactiveConfirmation(),
                    null, null, null);
        }
        if (args.length < 9 || args.length > 10 || !"--postgres-admin-user".equals(args[3]) || args[4].isBlank()
                || !"--rabbitmq-admin-user".equals(args[5]) || args[6].isBlank()
                || !"--elasticsearch-admin-user".equals(args[7]) || args[8].isBlank()) {
            throw new IllegalArgumentException(USAGE);
        }
        return resetWithAdministrators(envPath(args[1]), environment, ossMode, resetConfirmation(args),
                args[4], args[6], args[8]);
    }

    private static String resetWithAdministrators(Path file, Map<String, String> environment,
            MaintenanceReset.OssMode ossMode, MaintenanceReset.Confirmation confirmation,
            String configuredPostgres, String configuredRabbit,
            String configuredSearch) throws IOException, SQLException {
        return withAdministrator("PostgreSQL", configuredPostgres, (postgres, postgresPassword) -> {
            MaintenanceReset.checkPostgresAdministrator(file, environment, postgres, postgresPassword);
            return withAdministrator("RabbitMQ", configuredRabbit, (rabbit, rabbitPassword) -> {
                String rabbitSecret = new String(rabbitPassword);
                MaintenanceReset.checkRabbitAdministrator(file, environment, rabbit, rabbitSecret);
                return withAdministrator("Elasticsearch", configuredSearch, (search, searchPassword) ->
                        MaintenanceReset.run(file, environment, ossMode, confirmation, postgres, postgresPassword,
                                rabbit, rabbitSecret, search, new String(searchPassword)));
            });
        });
    }

    private static MaintenanceReset.Confirmation interactiveConfirmation() {
        return preview -> {
            var console = terminal("reset confirmation");
            console.printf("%s%n", preview);
            return console.readLine("Enter the full confirmation token to reset, or press Enter to cancel: ");
        };
    }

    private static MaintenanceReset.Confirmation resetConfirmation(String[] args) {
        if (args.length == 9) {
            return null;
        }
        String option = args[9];
        if (INTERACTIVE.equals(option)) {
            return interactiveConfirmation();
        }
        if (!option.startsWith(CONFIRM) || option.length() == CONFIRM.length()) {
            throw new IllegalArgumentException(USAGE);
        }
        return preview -> option.substring(CONFIRM.length());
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
        if (!init && args.length != 3 && !("seed".equals(args[1]) && args.length == 4)) {
            throw new IllegalArgumentException(USAGE);
        }
        String admin = init ? initAdministrator(args) : null;
        Path file = envPath(args[2]);
        var settings = DatabaseSettings.load(file, environment);
        return switch (args[1]) {
            case "init" -> initializeDatabase(settings, admin, environment.get("POSTGRES_INIT_ADMIN_PASSWORD"));
            case "migrate" -> "Applied migrations: " + new PostgresMaintenance(settings).migrate();
            case "seed" -> DemoSeed.seed(settings, ExternalSettings.load(file, environment), seedOutput(args, file));
            default -> throw new IllegalArgumentException(USAGE);
        };
    }

    private static Path seedOutput(String[] args, Path file) {
        if (args.length == 3) {
            return file.toAbsolutePath().getParent().resolve(".project2");
        }
        if (!args[3].startsWith(OUTPUT_DIR) || args[3].substring(OUTPUT_DIR.length()).isBlank()) {
            throw new IllegalArgumentException(USAGE);
        }
        return Path.of(args[3].substring(OUTPUT_DIR.length())).toAbsolutePath().normalize();
    }

    private static String initializeDatabase(DatabaseSettings settings, String admin, String injectedPassword)
            throws IOException, SQLException {
        var postgres = new PostgresMaintenance(settings);
        if (postgres.isInitialized()) {
            return "Database already initialized; skipped initialization and migrations";
        }
        if (admin == null || injectedPassword == null) {
            return withAdministrator("PostgreSQL", admin,
                    (username, password) -> "Applied migrations: " + postgres.initialize(username, password));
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
        if (args.length != 5 || !args[1].equals("create-admin") || !args[3].equals("--email")) {
            throw new IllegalArgumentException(USAGE);
        }
        var settings = DatabaseSettings.load(envPath(args[2]), environment);
        return switch (AccountSetup.inviteAdministrator(settings, args[4])) {
            case CREATED -> "Administrator invitation queued";
            case ALREADY_PENDING -> "Administrator invitation already pending";
            case ALREADY_ACTIVE -> "Administrator already active";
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
        String run(String username, char[] password) throws IOException, SQLException;
    }

    private static Console terminal(String service) {
        var console = System.console();
        if (console == null || !console.isTerminal()) {
            throw new IllegalStateException("A terminal is required for " + service);
        }
        return console;
    }

    private static String withAdministrator(String service, String configured, AdministratorOperation operation)
            throws IOException, SQLException {
        var console = terminal(service);
        String username = configured == null ? console.readLine("%s administrator username: ", service) : configured;
        if (username == null || username.isBlank()) {
            throw new IllegalArgumentException(service + " administrator username is required");
        }
        char[] password = console.readPassword("%s administrator password: ", service);
        if (password == null || password.length == 0) {
            throw new IllegalArgumentException(service + " administrator password is required");
        }
        try {
            return operation.run(configured == null ? username.strip() : username, password);
        } finally {
            Arrays.fill(password, '\0');
        }
    }
}
