package io.github.iy88.project2.http;

import io.github.iy88.project2.account.AccountSessionIdentity;
import io.github.iy88.project2.redis.RedisStringCache;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

final class SessionTestFixture implements AutoCloseable {
    final UUID id = UUID.randomUUID();
    final TestClock clock = new TestClock();
    private final String database = "i0102_" + UUID.randomUUID().toString().replace("-", "");
    private final String role = database + "_app";
    private final String namespace = database;
    private final JdbcTemplate admin;
    private final JdbcTemplate jdbc;
    private final AnnotationConfigApplicationContext context;
    private final RedisClient client;
    private final StatefulRedisConnection<String, String> connection;
    final SessionRedis redis;

    SessionTestFixture() throws IOException {
        var pg = properties("it.dbInitEnvFile");
        var cache = properties("it.envFile");
        String url = pg.getProperty("DATABASE_URL");
        if (!url.endsWith("/postgres")) {
            throw new IllegalArgumentException("Test administrator URL must use the postgres maintenance database");
        }
        String server = url.substring(0, url.lastIndexOf('/') + 1);
        String username = pg.getProperty("DATABASE_USERNAME");
        String password = pg.getProperty("DATABASE_PASSWORD");
        admin = new JdbcTemplate(source(url, username, password));
        var appPassword = UUID.randomUUID().toString();
        admin.execute("CREATE ROLE " + role + " LOGIN PASSWORD '" + appPassword + "'");
        context = new AnnotationConfigApplicationContext();
        try {
            admin.execute("CREATE DATABASE " + database);
            var migrationSource = source(server + database, username, password);
            prepareDatabase(migrationSource);
            var dataSource = source(server + database, role, appPassword);
            jdbc = new JdbcTemplate(dataSource);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("session-it", Map.of(
                    "spring.flyway.enabled", "false", "spring.jpa.hibernate.ddl-auto", "none")));
            context.registerBean(PGSimpleDataSource.class, () -> dataSource);
            context.register(JpaTestConfiguration.class, SessionGuardStore.class);
            context.refresh();
            client = RedisClient.create(cache.getProperty("REDIS_URL"));
            try {
                connection = client.connect();
            } catch (RuntimeException failure) {
                client.shutdown();
                throw failure;
            }
            redis = new SessionRedis(connection, namespace);
        } catch (RuntimeException failure) {
            context.close();
            dropDatabase();
            throw failure;
        }
    }

    private void prepareDatabase(PGSimpleDataSource source) {
        var owner = new JdbcTemplate(source);
        owner.execute("CREATE EXTENSION IF NOT EXISTS vector");
        var flyway = Flyway.configure().dataSource(source).defaultSchema("public").load();
        if (flyway.migrate().migrationsExecuted <= 0 || flyway.migrate().migrationsExecuted != 0) {
            throw new IllegalStateException("Session integration schema migration must be repeatable");
        }
        owner.update("""
                INSERT INTO public.account
                (id, email_normalized, display_name, password_hash, email_verified_at, role,
                 teacher_qualification_status, account_status)
                VALUES (?, 'student@example.test', 'Example student', 'not-used', now(),
                        'STUDENT', 'NONE', 'ENABLED')
                """, id);
        owner.update("""
                INSERT INTO public.async_runtime_state (singleton,gate_state,recovery_epoch,topology_version)
                VALUES (true,'OPEN',?,'account-security-it') ON CONFLICT DO NOTHING
                """, UUID.randomUUID());
        owner.execute("GRANT USAGE ON SCHEMA public TO " + role);
        owner.execute("GRANT SELECT ON public.async_runtime_state TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE ON public.async_outbox TO " + role);
        owner.execute("GRANT SELECT, UPDATE ON public.account TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON public.session_guard, public.session_revocation TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON public.account_email_verification, "
                + "public.account_security_request, public.account_security_audit TO " + role);
    }

    JdbcTemplate jdbc() {
        return jdbc;
    }

    PlatformTransactionManager transactions() {
        return context.getBean(PlatformTransactionManager.class);
    }

    SessionGuardStore guards() {
        return context.getBean(SessionGuardStore.class);
    }

    SessionSettings settings() {
        return new SessionSettings(clock, Duration.ofDays(30), Duration.ofDays(7), Duration.ofSeconds(60),
                new EntryTokenCodec(Base64.getUrlEncoder().encodeToString(new byte[32])));
    }

    AccountSessionService service(SessionRedis cache, AccountSessionIdentity account) {
        var settings = settings();
        var beans = new StaticListableBeanFactory();
        if (account != null) {
            beans.addBean("account", account);
        }
        return new AccountSessionService(new AccountIdentityProvider(beans.getBeanProvider(AccountSessionIdentity.class)),
                context.getBean(SessionGuardStore.class), cache, settings,
                context.getBean(PlatformTransactionManager.class));
    }

    int count(String table) {
        return switch (table) {
            case "session_guard" -> jdbc.queryForObject("SELECT COUNT(*) FROM public.session_guard", Integer.class);
            case "session_revocation" ->
                jdbc.queryForObject("SELECT COUNT(*) FROM public.session_revocation", Integer.class);
            default -> throw new IllegalArgumentException("Not a session table");
        };
    }

    @Override
    public void close() {
        try {
            new RedisStringCache(connection.sync(), namespace).clearNamespace();
        } finally {
            try {
                connection.close();
                client.shutdown();
            } finally {
                context.close();
                dropDatabase();
            }
        }
    }

    private void dropDatabase() {
        admin.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        admin.execute("DROP ROLE IF EXISTS " + role);
    }

    private static PGSimpleDataSource source(String url, String username, String password) {
        var source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(username);
        source.setPassword(password);
        return source;
    }

    private static Properties properties(String name) throws IOException {
        var values = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty(name)))) {
            values.load(reader);
        }
        if (!"dev".equals(values.getProperty("APP_ENV"))) {
            throw new IllegalArgumentException("Integration requires a disposable dev environment");
        }
        return values;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class JpaTestConfiguration { }

    static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-12-07T10:00:00Z");

        void tick(Duration interval) {
            now = now.plus(interval);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
