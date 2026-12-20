import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

final class ReleasePreflight {
    private static final int TIMEOUT_MS = 5000;
    private static final int QUERY_TIMEOUT_SECONDS = 10;

    private ReleasePreflight() {}

    public static void main(String[] args) {
        if (args.length < 1 || args.length > 2) {
            System.err.println("Usage: ReleasePreflight <maintenance.env> [queue1,queue2]");
            System.exit(2);
        }
        try {
            Properties settings = load(Path.of(args[0]));
            List<String> queues = queues(args.length == 2 ? args[1] : "");
            System.out.println(run(settings, queues));
        } catch (Exception failure) {
            System.err.println("Release preflight failed: " + safeMessage(failure));
            System.exit(1);
        }
    }

    private static Properties load(Path file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        if (!"prod".equals(properties.getProperty("APP_ENV"))) {
            throw new IllegalStateException("maintenance environment must set APP_ENV=prod");
        }
        return properties;
    }

    private static List<String> queues(String text) {
        List<String> result = new ArrayList<>();
        for (String value : text.split(",")) {
            String queue = value.strip();
            if (queue.isEmpty()) {
                continue;
            }
            if (!queue.matches("project2\\.(task|event|dead)\\.[A-Za-z0-9._-]+")) {
                throw new IllegalArgumentException("Invalid RabbitMQ queue name");
            }
            result.add(queue);
        }
        return result;
    }

    private static String run(Properties settings, List<String> queues) throws Exception {
        String url = required(settings, "DATABASE_URL");
        if (!url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("DATABASE_URL must be a PostgreSQL JDBC URL");
        }
        Class.forName("org.postgresql.Driver");
        DriverManager.setLoginTimeout(10);
        verifyApplicationConnection(url, settings);
        List<AppliedMigration> applied = new ArrayList<>();
        String gateState;
        String recoveryEpoch;
        String topologyVersion;
        List<String> pending = new ArrayList<>();
        try (Connection owner = DriverManager.getConnection(
                url, required(settings, "DATABASE_OWNER_USERNAME"), required(settings, "DATABASE_OWNER_PASSWORD"))) {
            try (Statement statement = owner.createStatement()) {
                statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
                try (ResultSet rows = statement.executeQuery(
                        "SELECT 1 FROM project2_maintenance.db_init_state WHERE singleton")) {
                    if (!rows.next()) {
                        throw new IllegalStateException("Database is not initialized; run maintenance db init");
                    }
                } catch (SQLException failure) {
                    throw new IllegalStateException("Database is not initialized; run maintenance db init");
                }
                try (ResultSet rows = statement.executeQuery(
                        "SELECT version, script, checksum, success FROM public.flyway_schema_history ORDER BY installed_rank")) {
                    while (rows.next()) {
                        applied.add(new AppliedMigration(rows.getString(1), rows.getString(2),
                                rows.getString(3), rows.getBoolean(4)));
                    }
                }
                try (ResultSet rows = statement.executeQuery(
                        "SELECT gate_state::text, recovery_epoch::text, topology_version FROM public.async_runtime_state WHERE singleton")) {
                    if (!rows.next()) {
                        throw new IllegalStateException("Async runtime state is not initialized");
                    }
                    gateState = rows.getString(1);
                    recoveryEpoch = rows.getString(2);
                    topologyVersion = rows.getString(3);
                }
                try (ResultSet rows = statement.executeQuery("""
                        SELECT DISTINCT routing_key FROM public.async_outbox
                        WHERE publish_state = 'PENDING' AND destination = 'project2.task'
                          AND recovery_epoch = (SELECT recovery_epoch FROM public.async_runtime_state WHERE singleton)
                        """)) {
                    while (rows.next()) {
                        pending.add("project2.task." + rows.getString(1));
                    }
                }
                if (topologyVersion == null || topologyVersion.isBlank()) {
                    throw new IllegalStateException("Async runtime topology version is blank");
                }
            }
        }

        if (!topologyVersion.equals(required(settings, "RABBITMQ_TOPOLOGY_VERSION"))) {
            throw new IllegalStateException("Topology version disagrees with the database");
        }
        Map<String, QueueState> queueStates = new LinkedHashMap<>();
        Object consumer = openConnection(settings, "project2-release-preflight-consumer",
                required(settings, "RABBITMQ_CONSUMER_USERNAME"), required(settings, "RABBITMQ_CONSUMER_PASSWORD"));
        try {
            Object publisher = openConnection(settings, "project2-release-preflight-publisher",
                    required(settings, "RABBITMQ_PUBLISHER_USERNAME"),
                    required(settings, "RABBITMQ_PUBLISHER_PASSWORD"));
            closeConnection(publisher);
            for (String queue : queues) {
                var state = inspectQueue(consumer, queue);
                queueStates.put(queue, new QueueState(state.exists(), state.nonEmpty() || pending.contains(queue)));
            }
        } finally {
            closeConnection(consumer);
        }
        return json(applied, gateState, recoveryEpoch, topologyVersion, queueStates);
    }

    private static void verifyApplicationConnection(String url, Properties settings) throws SQLException {
        try (Connection application = DriverManager.getConnection(
                url, required(settings, "DATABASE_USERNAME"), required(settings, "DATABASE_PASSWORD"));
             Statement statement = application.createStatement()) {
            statement.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
            statement.execute("SELECT 1");
        }
    }

    private static Object openConnection(Properties settings, String name, String username, String password)
            throws Exception {
        String host = required(settings, "RABBITMQ_HOST");
        int port;
        try {
            port = Integer.parseInt(required(settings, "RABBITMQ_PORT"));
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("RABBITMQ_PORT must be an integer");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("RABBITMQ_PORT must be between 1 and 65535");
        }
        String vhost = required(settings, "RABBITMQ_VHOST");
        Class<?> factoryClass = Class.forName("com.rabbitmq.client.ConnectionFactory");
        Object factory = factoryClass.getConstructor().newInstance();
        factoryClass.getMethod("setHost", String.class).invoke(factory, host);
        factoryClass.getMethod("setPort", int.class).invoke(factory, port);
        factoryClass.getMethod("setVirtualHost", String.class).invoke(factory, vhost);
        factoryClass.getMethod("setUsername", String.class).invoke(factory, username);
        factoryClass.getMethod("setPassword", String.class).invoke(factory, password);
        factoryClass.getMethod("setConnectionTimeout", int.class).invoke(factory, TIMEOUT_MS);
        factoryClass.getMethod("setHandshakeTimeout", int.class).invoke(factory, TIMEOUT_MS);
        factoryClass.getMethod("setShutdownTimeout", int.class).invoke(factory, TIMEOUT_MS);
        factoryClass.getMethod("setAutomaticRecoveryEnabled", boolean.class).invoke(factory, false);
        return factoryClass.getMethod("newConnection", String.class).invoke(factory, name);
    }

    private static QueueState inspectQueue(Object connection, String queue) {
        Object channel = null;
        try {
            channel = createChannel(connection);
            Object ok = channelClass().getMethod("queueDeclarePassive", String.class).invoke(channel, queue);
            int count = (Integer) Class.forName("com.rabbitmq.client.AMQP$Queue$DeclareOk")
                    .getMethod("getMessageCount").invoke(ok);
            return new QueueState(true, count > 0);
        } catch (Exception failure) {
            return new QueueState(false, false);
        } finally {
            closeChannel(channel);
        }
    }

    private static Object createChannel(Object connection) throws Exception {
        return Class.forName("com.rabbitmq.client.Connection").getMethod("createChannel").invoke(connection);
    }

    private static Class<?> channelClass() throws ClassNotFoundException {
        return Class.forName("com.rabbitmq.client.Channel");
    }

    private static void closeChannel(Object channel) {
        if (channel == null) {
            return;
        }
        try {
            channelClass().getMethod("close").invoke(channel);
        } catch (Exception ignored) {
            // Best-effort cleanup for rejected passive declarations or peeked messages.
        }
    }

    private static void closeConnection(Object connection) {
        if (connection == null) {
            return;
        }
        try {
            Class.forName("com.rabbitmq.client.Connection").getMethod("close").invoke(connection);
        } catch (Exception ignored) {
            // Best-effort cleanup after preflight probes.
        }
    }

    private static String required(Properties properties, String key) {
        String value = properties.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(key + " is required for release preflight");
        }
        return value;
    }

    private static String safeMessage(Throwable failure) {
        Throwable current = failure;
        while ((current instanceof InvocationTargetException
                || current instanceof java.lang.reflect.UndeclaredThrowableException)
                && current.getCause() != null) {
            current = current.getCause();
        }
        if (current instanceof SQLException) {
            return "database operation failed";
        }
        String message = current.getMessage();
        if (message == null || message.isBlank()) {
            return current.getClass().getSimpleName();
        }
        String singleLine = message.replace('\n', ' ').replace('\r', ' ');
        return singleLine.length() > 200 ? singleLine.substring(0, 200) : singleLine;
    }

    private static String json(List<AppliedMigration> applied, String gateState, String recoveryEpoch,
            String topologyVersion, Map<String, QueueState> queues) {
        StringBuilder out = new StringBuilder(512);
        out.append("{\"initialized\":true,\"applied\":[");
        for (int index = 0; index < applied.size(); index++) {
            AppliedMigration migration = applied.get(index);
            if (index > 0) {
                out.append(',');
            }
            out.append("{\"version\":\"").append(escape(migration.version))
                    .append("\",\"script\":\"").append(escape(migration.script))
                    .append("\",\"checksum\":\"").append(escape(migration.checksum))
                    .append("\",\"success\":").append(migration.success).append('}');
        }
        out.append("],\"gateState\":\"").append(escape(gateState))
                .append("\",\"recoveryEpoch\":\"").append(escape(recoveryEpoch))
                .append("\",\"topologyVersion\":\"").append(escape(topologyVersion))
                .append("\",\"mqAccounts\":true,\"queues\":{");
        int position = 0;
        for (Map.Entry<String, QueueState> entry : queues.entrySet()) {
            if (position++ > 0) {
                out.append(',');
            }
            QueueState state = entry.getValue();
            out.append('"').append(escape(entry.getKey())).append("\":{\"exists\":")
                    .append(state.exists).append(",\"nonEmpty\":").append(state.nonEmpty).append('}');
        }
        out.append("}}");
        return out.toString();
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        StringBuilder escaped = new StringBuilder(value.length() + 8);
        for (int index = 0; index < value.length(); index++) {
            char character = value.charAt(index);
            switch (character) {
                case '"' -> escaped.append("\\\"");
                case '\\' -> escaped.append("\\\\");
                case '\n' -> escaped.append("\\n");
                case '\r' -> escaped.append("\\r");
                case '\t' -> escaped.append("\\t");
                default -> {
                    if (character < 0x20) {
                        escaped.append(String.format("\\u%04x", (int) character));
                    } else {
                        escaped.append(character);
                    }
                }
            }
        }
        return escaped.toString();
    }

    private record AppliedMigration(String version, String script, String checksum, boolean success) {}

    private record QueueState(boolean exists, boolean nonEmpty) {}
}
