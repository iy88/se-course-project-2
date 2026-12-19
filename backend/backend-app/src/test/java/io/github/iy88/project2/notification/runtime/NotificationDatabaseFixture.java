package io.github.iy88.project2.notification.runtime;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

public final class NotificationDatabaseFixture {
    private NotificationDatabaseFixture() {
    }

    public static void withIsolatedDatabase(String prefix, IsolatedScenario scenario) throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String database = prefix + UUID.randomUUID().toString().replace("-", "");
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        try {
            var source = admin.source(database);
            Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
            UUID epoch = UUID.randomUUID();
            new JdbcTemplate(source).update("""
                    INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                    VALUES (true, 'OPEN', ?, 'notification-outbox-it')
                    """, epoch);
            scenario.run(source, epoch);
        } finally {
            adminJdbc.execute("DROP DATABASE " + database + " WITH (FORCE)");
        }
    }

    @FunctionalInterface
    public interface IsolatedScenario {
        void run(PGSimpleDataSource source, UUID epoch) throws Exception;
    }

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            return new AdminSettings(properties.getProperty("DATABASE_URL"),
                    properties.getProperty("DATABASE_USERNAME"), properties.getProperty("DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, url.lastIndexOf('/') + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }
    }
}
