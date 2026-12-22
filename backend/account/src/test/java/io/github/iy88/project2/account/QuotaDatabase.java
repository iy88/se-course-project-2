package io.github.iy88.project2.account;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.UUID;

import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** Shares the account integration configuration while isolating quota suites that truncate their ledger. */
public final class QuotaDatabase implements AutoCloseable {
    private final String database = "quota_it_" + UUID.randomUUID().toString().replace("-", "");
    private JdbcTemplate admin;

    public PGSimpleDataSource open() throws IOException {
        String file = System.getProperty("it.dbInitEnvFile");
        if (file == null || file.isBlank()) {
            return dedicatedSource();
        }
        var settings = AccountPersistenceIT.AdminSettings.load(Path.of(file));
        if (!"postgres".equals(settings.database())) {
            throw new IllegalStateException("Expected the test maintenance database");
        }
        var maintenance = new JdbcTemplate(settings.source(settings.database()));
        maintenance.execute("CREATE DATABASE " + database);
        admin = maintenance;
        var source = settings.source(database);
        new JdbcTemplate(source).execute("CREATE EXTENSION IF NOT EXISTS vector");
        return source;
    }

    private static PGSimpleDataSource dedicatedSource() {
        String url = System.getenv("I02_PG_TEST_URL");
        String username = System.getenv("I02_PG_TEST_USERNAME");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/.+") && username != null,
                "Set it.dbInitEnvFile or provide an isolated loopback PostgreSQL database");
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(username);
        source.setPassword(System.getenv().getOrDefault("I02_PG_TEST_PASSWORD", ""));
        return source;
    }

    @Override
    public void close() {
        if (admin != null) {
            admin.execute("DROP DATABASE " + database);
        }
    }
}
