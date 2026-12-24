package loadtest.env;

import static loadtest.env.RunConfiguration.require;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;
import io.github.iy88.project2.maintenance.database.PostgresMaintenance;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Properties;

final class PostgresResources {
    static final String COMPONENT = "PostgreSQL";
    private final DatabaseSettings database;
    private final String dbName;
    private final String username;
    private final String password;

    PostgresResources(Properties runtime, Properties admin) {
        database = new DatabaseSettings(runtime.getProperty("DATABASE_URL"), runtime.getProperty("DATABASE_USERNAME"),
                runtime.getProperty("DATABASE_PASSWORD"), "dev", runtime.getProperty("DATABASE_OWNER_USERNAME"),
                runtime.getProperty("DATABASE_OWNER_PASSWORD"), runtime.getProperty("RABBITMQ_TOPOLOGY_VERSION"),
                java.time.Duration.parse(runtime.getProperty("ACCOUNT_INVITATION_TTL", "P1D")));
        database.requireLocalDevelopmentDatabase();
        dbName = database.dataSource().getDatabaseName();
        username = RunConfiguration.required(admin, "POSTGRES_ADMIN_USERNAME");
        password = RunConfiguration.required(admin, "POSTGRES_ADMIN_PASSWORD");
        require(!username.equals(database.owner()) && !username.equals(database.username()),
                "PostgreSQL administrator must differ from run accounts");
    }

    Connection lockRun() throws SQLException {
        var connection = connect();
        try {
            require("true".equals(query(connection,
                    "SELECT pg_try_advisory_lock(hashtextextended(?, 0))::text", "project2.loadtest." + dbName)),
                    "Another environment operation owns this run identifier");
            return connection;
        } catch (SQLException | RuntimeException failure) {
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    String preflight() throws SQLException {
        try (var connection = connect()) {
            requireAbsent(connection);
            require(query(connection, "SELECT name FROM pg_available_extensions WHERE name = 'vector'") != null,
                    "PostgreSQL vector extension is unavailable");
            return identity(connection);
        }
    }

    void initialize(String expected, Ownership ownership) throws Exception {
        require(expected.equals(preflight()), "PostgreSQL cluster changed before initialization");
        ownership.record(COMPONENT, expected);
        var postgres = new PostgresMaintenance(database);
        char[] secret = password.toCharArray();
        try {
            postgres.initialize(username, secret);
            require(postgres.isInitialized(), "PostgreSQL initialization did not complete");
            try (var connection = connect()) {
                require(expected.equals(identity(connection)), "PostgreSQL cluster changed during initialization");
                capture(connection, ownership);
            }
        } catch (Exception failure) {
            // Persist OIDs of a partially created database and roles when the same cluster is still reachable.
            try (var connection = connect()) {
                require(expected.equals(identity(connection)), "PostgreSQL cluster changed during initialization");
                capture(connection, ownership);
            } catch (Exception suppressed) {
                failure.addSuppressed(suppressed);
            }
            throw failure;
        } finally {
            Arrays.fill(secret, '\0');
        }
    }

    void cleanup(Ownership ownership) throws SQLException {
        try (var connection = connect()) {
            require(ownership.identity(COMPONENT).equals(identity(connection)), "PostgreSQL cluster differs from the owned cluster");
            try (var guard = connection.createStatement()) {
                guard.execute("SELECT pg_advisory_lock(hashtextextended('project2.db.init', 0))");
            }
            String capturedDatabase = ownership.identity(COMPONENT + ".database");
            String actualDatabase = databaseOid(connection);
            String capturedOwner = ownership.identity(COMPONENT + ".owner");
            String ownerRole = roleOid(connection, database.owner());
            String capturedApp = ownership.identity(COMPONENT + ".app");
            String appRole = roleOid(connection, database.username());
            require(matches(capturedDatabase, actualDatabase) && matches(capturedOwner, ownerRole)
                    && matches(capturedApp, appRole), "PostgreSQL run identities changed before cleanup");
            if (actualDatabase != null) {
                require(database.owner().equals(query(connection,
                        "SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname = ?", dbName)),
                        "PostgreSQL run database has an unexpected owner");
                require(query(connection, "SELECT pid::text FROM pg_stat_activity WHERE datname = ? LIMIT 1", dbName) == null,
                        "Stop PostgreSQL connections to the run database before cleanup");
                execute(connection, "DROP DATABASE ", dbName);
            }
            if (appRole != null) {
                execute(connection, "DROP ROLE ", database.username());
            }
            if (ownerRole != null) {
                execute(connection, "DROP ROLE ", database.owner());
            }
            requireAbsent(connection);
        }
    }

    private static boolean matches(String captured, String actual) {
        return captured == null || actual == null || captured.equals(actual);
    }

    private void capture(Connection connection, Ownership ownership) throws Exception {
        String owner = roleOid(connection, database.owner());
        String app = roleOid(connection, database.username());
        String db = databaseOid(connection);
        if (owner != null) {
            ownership.record(COMPONENT + ".owner", owner);
        }
        if (app != null) {
            ownership.record(COMPONENT + ".app", app);
        }
        if (db != null) {
            ownership.record(COMPONENT + ".database", db);
        }
    }

    private String databaseOid(Connection connection) throws SQLException {
        return query(connection, "SELECT oid::text FROM pg_database WHERE datname = ?", dbName);
    }

    private static String roleOid(Connection connection, String name) throws SQLException {
        return query(connection, "SELECT oid::text FROM pg_roles WHERE rolname = ?", name);
    }

    private void requireAbsent(Connection connection) throws SQLException {
        require(databaseOid(connection) == null && roleOid(connection, database.owner()) == null
                && roleOid(connection, database.username()) == null,
                "PostgreSQL run database or login roles already exist");
    }

    private Connection connect() throws SQLException {
        var source = database.dataSource(username, password);
        source.setDatabaseName("postgres");
        source.setConnectTimeout(5);
        source.setSocketTimeout(10);
        return source.getConnection();
    }

    private static String identity(Connection connection) throws SQLException {
        require("true".equals(query(connection, "SELECT rolsuper::text FROM pg_roles WHERE rolname = current_user")),
                "PostgreSQL load testing requires a superuser");
        String identity = query(connection, "SELECT system_identifier::text FROM pg_control_system()");
        require(identity != null && identity.matches("[0-9]+"), "PostgreSQL system identifier is unavailable");
        return identity;
    }

    private static void execute(Connection connection, String command, String identifier) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.execute(command + statement.enquoteIdentifier(identifier, true));
        }
    }

    private static String query(Connection connection, String sql, String... parameters) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setString(i + 1, parameters[i]);
            }
            try (var result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }
}
