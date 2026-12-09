package io.github.iy88.project2.maintenance.database;

import io.github.iy88.project2.maintenance.config.DatabaseSettings;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Set;

import org.flywaydb.core.Flyway;
import org.postgresql.PGConnection;
import org.postgresql.ds.PGSimpleDataSource;
import org.postgresql.util.PasswordUtil;

public final class PostgresMaintenance {

    private final DatabaseSettings settings;
    private final PGSimpleDataSource ownerSource;
    private final String database;

    public PostgresMaintenance(DatabaseSettings settings) {
        this.settings = settings;
        ownerSource = settings.ownerDataSource();
        database = ownerSource.getDatabaseName();
        requireIdentifier(database, "DATABASE_URL database name");
        requireIdentifier(settings.username(), "DATABASE_USERNAME");
        requireIdentifier(settings.owner(), "DATABASE_OWNER_USERNAME");
        if (Set.of("postgres", "template0", "template1").contains(database)) {
            throw new IllegalArgumentException("DATABASE_URL must refer to a dedicated application database");
        }
    }

    public boolean isInitialized() throws SQLException {
        try (Connection owner = connect(ownerSource)) {
            requireOwner(owner);
            if (!"true".equals(readFirstColumn(owner, """
                    SELECT EXISTS (
                        SELECT 1
                        FROM pg_catalog.pg_class c
                        JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
                        WHERE n.nspname = 'project2_maintenance' AND c.relname = 'db_init_state'
                            AND c.relkind = 'r' AND c.relowner = CURRENT_USER::regrole
                            AND n.nspowner = CURRENT_USER::regrole
                    )::text
                    """))) {
                return false;
            }
            return "true".equals(readFirstColumn(owner, """
                    SELECT EXISTS (SELECT 1 FROM project2_maintenance.db_init_state WHERE singleton)::text
                    """));
        } catch (SQLException failure) {
            String sqlState = failure.getSQLState();
            if (sqlState != null && Set.of("3D000", "28000", "28P01").contains(sqlState)) {
                return false;
            }
            throw failure;
        }
    }

    public int initialize(String admin, char[] password) throws SQLException {
        if (isInitialized()) {
            return 0;
        }
        if (settings.username().equals(admin) || settings.owner().equals(admin)) {
            throw new IllegalArgumentException("PostgreSQL administrator, owner and application login must differ");
        }
        if (settings.password() == null || settings.password().isBlank()) {
            throw new IllegalArgumentException("DATABASE_PASSWORD is required for db init");
        }

        var adminSource = settings.dataSource(admin, new String(password));
        adminSource.setDatabaseName("postgres");
        try (Connection connection = connect(adminSource)) {
            // Roles are cluster-wide, so two initializations must not create the same role concurrently.
            if (!"true".equals(lookup(connection, """
                    SELECT pg_try_advisory_lock(hashtextextended(?, 0))::text
                    """, "project2.db.init"))) {
                throw new IllegalStateException("Another Project2 database initialization is in progress");
            }
            String currentOwner = databaseOwner(connection);
            if (currentOwner != null && !settings.owner().equals(currentOwner)) {
                throw new IllegalStateException("The configured owner does not own the existing database");
            }
            if (currentOwner != null && isInitialized()) {
                return 0;
            }
            String topologyVersion = settings.requiredTopologyVersion();
            connection.setAutoCommit(false);
            createRoleIfMissing(connection, settings.owner(), settings.ownerPassword());
            createRoleIfMissing(connection, settings.username(), settings.password());
            requireUnprivilegedLogin(connection, settings.owner());
            requireUnprivilegedLogin(connection, settings.username());
            connection.commit();
            connection.setAutoCommit(true);

            if (currentOwner == null) {
                execute(connection, "CREATE DATABASE " + identifier(connection, database)
                        + " OWNER " + identifier(connection, settings.owner()));
            }
            adminSource.setDatabaseName(database);
            return initializeDatabase(adminSource, topologyVersion);
        }
    }

    private int initializeDatabase(PGSimpleDataSource adminSource, String topologyVersion) throws SQLException {
        try (Connection owner = connect(ownerSource)) {
            requireOwner(owner);
            String app = identifier(owner, settings.username());
            String target = identifier(owner, database);
            boolean needsConnect = "false".equals(lookup(owner,
                    "SELECT has_database_privilege(?, current_database(), 'CONNECT')::text", settings.username()));
            if (needsConnect) {
                execute(owner, "GRANT CONNECT ON DATABASE " + target + " TO " + app);
            }
            try {
                requireApplicationConnection();
                try (Connection admin = connect(adminSource)) {
                    execute(admin, "CREATE EXTENSION IF NOT EXISTS vector");
                }
                int applied = applyMigrations(owner);
                configureAccess(owner);
                AsyncRuntimeInitializer.initialize(settings, topologyVersion);
                markInitialized(owner);
                return applied;
            } catch (SQLException | RuntimeException failure) {
                if (needsConnect) {
                    try (Connection cleanup = connect(ownerSource)) {
                        execute(cleanup, "REVOKE CONNECT ON DATABASE " + target + " FROM " + app);
                    } catch (SQLException | RuntimeException cleanupFailure) {
                        failure.addSuppressed(cleanupFailure);
                    }
                }
                throw failure;
            }
        }
    }

    private void markInitialized(Connection owner) throws SQLException {
        // The operations marker lives outside public so a business-data reset cannot remove it.
        owner.setAutoCommit(false);
        execute(owner, "CREATE SCHEMA IF NOT EXISTS project2_maintenance");
        execute(owner, "REVOKE ALL ON SCHEMA project2_maintenance FROM PUBLIC");
        execute(owner, """
                CREATE TABLE IF NOT EXISTS project2_maintenance.db_init_state (
                    singleton boolean PRIMARY KEY CHECK (singleton),
                    completed_at timestamptz NOT NULL DEFAULT clock_timestamp()
                )
                """);
        execute(owner, """
                INSERT INTO project2_maintenance.db_init_state (singleton) VALUES (true)
                ON CONFLICT (singleton) DO NOTHING
                """);
        owner.commit();
        owner.setAutoCommit(true);
    }

    public int migrate() throws SQLException {
        try (Connection owner = connect(ownerSource)) {
            requireOwner(owner);
            requireUnprivilegedLogin(owner, settings.username());
            requireApplicationConnection();
            return applyMigrations(owner);
        }
    }

    public void checkResetTarget() throws SQLException {
        requireApplicationConnection();
        try (Connection owner = connect(ownerSource)) {
            requireOwner(owner);
            requireUnprivilegedLogin(owner, settings.username());
            requireNoOtherApplicationSessions(owner);
        }
    }

    public void checkResetAdministrator(String administrator, char[] password) throws SQLException {
        if (settings.username().equals(administrator) || settings.owner().equals(administrator)) {
            throw new IllegalArgumentException("PostgreSQL reset administrator, owner and application login must differ");
        }
        var source = settings.dataSource(administrator, new String(password));
        try (Connection connection = connect(source)) {
            if (!"true".equals(readFirstColumn(connection, """
                    SELECT EXISTS (
                        SELECT 1 FROM pg_catalog.pg_roles WHERE rolname = CURRENT_USER AND rolsuper
                    )::text
                    """))) {
                throw new IllegalStateException("PostgreSQL reset requires a superuser on the target database");
            }
            requireNoOtherApplicationSessions(connection);
        }
    }

    public int resetData() throws SQLException {
        checkResetTarget();
        int applied = migrate();
        try (Connection owner = connect(ownerSource)) {
            requireOwner(owner);
            var tables = new ArrayList<String>();
            try (var statement = owner.prepareStatement("""
                    SELECT format('%I.%I', schemaname, tablename)
                    FROM pg_catalog.pg_tables
                    WHERE schemaname = 'public' AND tablename <> 'flyway_schema_history'
                    ORDER BY tablename
                    """); var rows = statement.executeQuery()) {
                while (rows.next()) {
                    tables.add(rows.getString(1));
                }
            }
            if (!tables.isEmpty()) {
                try (var statement = owner.createStatement()) {
                    statement.executeUpdate("TRUNCATE TABLE " + String.join(", ", tables)
                            + " RESTART IDENTITY CASCADE");
                }
            }
        }
        return applied;
    }

    private void requireNoOtherApplicationSessions(Connection owner) throws SQLException {
        try (var statement = owner.prepareStatement("""
                SELECT count(*)
                FROM pg_catalog.pg_stat_activity
                WHERE datname = current_database()
                  AND pid <> pg_backend_pid()
                  AND usename IN (?, ?)
                """)) {
            statement.setString(1, settings.username());
            statement.setString(2, settings.owner());
            try (var rows = statement.executeQuery()) {
                rows.next();
                int sessions = rows.getInt(1);
                if (sessions != 0) {
                    throw new IllegalStateException(
                            "Stop the application before reset; other database sessions remain: " + sessions);
                }
            }
        }
    }

    private void requireApplicationConnection() throws SQLException {
        try (Connection app = connect(settings.dataSource())) {
            if (!app.isValid(5)) {
                throw new IllegalStateException("PostgreSQL application connection validation failed");
            }
        }
    }

    private int applyMigrations(Connection owner) throws SQLException {
        int applied = Flyway.configure().dataSource(ownerSource).defaultSchema("public")
                .load().migrate().migrationsExecuted;
        grantApplicationAccess(owner);
        return applied;
    }

    private void configureAccess(Connection owner) throws SQLException {
        String target = identifier(owner, database);
        String app = identifier(owner, settings.username());
        owner.setAutoCommit(false);
        execute(owner, "REVOKE ALL ON DATABASE " + target + " FROM PUBLIC, " + app);
        execute(owner, "GRANT CONNECT ON DATABASE " + target + " TO " + app);
        execute(owner, "REVOKE ALL ON SCHEMA public FROM PUBLIC, " + app);
        execute(owner, "GRANT USAGE ON SCHEMA public TO " + app);
        owner.commit();
        owner.setAutoCommit(true);
    }

    private void grantApplicationAccess(Connection owner) throws SQLException {
        String app = identifier(owner, settings.username());
        owner.setAutoCommit(false);
        execute(owner, "GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA public TO " + app);
        execute(owner, "REVOKE ALL ON TABLE public.flyway_schema_history FROM " + app);
        execute(owner, "GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO " + app);
        owner.commit();
        owner.setAutoCommit(true);
    }

    private void requireOwner(Connection connection) throws SQLException {
        if (!settings.owner().equals(databaseOwner(connection))) {
            throw new IllegalStateException("The configured owner does not own the target database");
        }
    }

    private String databaseOwner(Connection connection) throws SQLException {
        return lookup(connection, "SELECT pg_get_userbyid(datdba) FROM pg_database WHERE datname = ?", database);
    }

    private static void createRoleIfMissing(Connection connection, String name, String secret) throws SQLException {
        if (lookup(connection, "SELECT rolname FROM pg_roles WHERE rolname = ?", name) != null) {
            return;
        }
        char[] password = secret.toCharArray();
        try {
            String verifier = PasswordUtil.encodeScramSha256(password);
            execute(connection, "CREATE ROLE " + identifier(connection, name)
                    + " LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS PASSWORD '" + verifier + "'");
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static void requireUnprivilegedLogin(Connection connection, String user) throws SQLException {
        if (lookup(connection, """
                SELECT rolname FROM pg_roles
                WHERE rolname = ? AND rolcanlogin
                  AND NOT (rolsuper OR rolcreatedb OR rolcreaterole OR rolreplication OR rolbypassrls)
                  AND NOT EXISTS (SELECT FROM pg_auth_members WHERE member = pg_roles.oid)
                """, user) == null) {
            throw new IllegalStateException("PostgreSQL requires a dedicated login without elevated privileges: " + user);
        }
    }

    private static Connection connect(PGSimpleDataSource source) throws SQLException {
        Connection connection = source.getConnection();
        try {
            if (!source.getDatabaseName().equals(connection.getCatalog())
                    || !source.getUser().equals(lookup(connection, "SELECT current_user WHERE current_user = ?",
                            source.getUser()))) {
                throw new IllegalStateException("PostgreSQL connection targets an unexpected database or login");
            }
            return connection;
        } catch (SQLException | RuntimeException error) {
            connection.close();
            throw error;
        }
    }

    private static String readFirstColumn(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement(); var rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getString(1) : null;
        }
    }

    private static String lookup(Connection connection, String sql, String value) throws SQLException {
        try (var statement = connection.prepareStatement(sql)) {
            statement.setString(1, value);
            try (var rows = statement.executeQuery()) {
                return rows.next() ? rows.getString(1) : null;
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.executeUpdate(sql);
        }
    }

    private static String identifier(Connection connection, String value) throws SQLException {
        return connection.unwrap(PGConnection.class).escapeIdentifier(value);
    }

    private static void requireIdentifier(String value, String key) {
        if (value == null || value.isBlank() || value.indexOf('\0') >= 0
                || value.getBytes(StandardCharsets.UTF_8).length > 63) {
            throw new IllegalArgumentException(key + " must be an explicit PostgreSQL identifier of at most 63 bytes");
        }
    }
}
