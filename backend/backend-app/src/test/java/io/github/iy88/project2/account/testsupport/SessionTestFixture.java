package io.github.iy88.project2.account.testsupport;

import io.github.iy88.project2.account.admin.AdminAccountRepository;
import io.github.iy88.project2.account.enrollment.AccountEnrollment;
import io.github.iy88.project2.account.kernel.AccountIdentityEvents;
import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.account.profile.AccountAvatarCleanup;
import io.github.iy88.project2.account.profile.AccountAvatarCleanupRepository;
import io.github.iy88.project2.account.profile.AccountAvatarCleanupTasks;
import io.github.iy88.project2.account.profile.AccountAvatarStorage;
import io.github.iy88.project2.account.profile.AvatarUploads;
import io.github.iy88.project2.account.profile.OwnAccountProfile;
import io.github.iy88.project2.account.security.AccountLifecycleSecurityController;
import io.github.iy88.project2.account.security.AccountLifecycleTestConfiguration;
import io.github.iy88.project2.account.session.AccountSessionRevocation;
import io.github.iy88.project2.account.session.AccountSessionService;
import io.github.iy88.project2.account.session.EntryTokenCodec;
import io.github.iy88.project2.account.session.SessionGuardStore;
import io.github.iy88.project2.account.session.SessionRedis;
import io.github.iy88.project2.account.session.AccountRateLimitSettings;
import io.github.iy88.project2.account.session.SessionSettings;
import io.github.iy88.project2.account.teacher.TeacherApplicationRepository;
import io.github.iy88.project2.account.teacher.TeacherApplications;
import io.github.iy88.project2.account.verification.AccountVerificationCrypto;
import io.github.iy88.project2.account.verification.AccountVerificationOutbox;
import io.github.iy88.project2.account.verification.AccountVerificationRepository;
import io.github.iy88.project2.account.verification.AccountVerificationSettings;
import io.github.iy88.project2.account.verification.AccountVerificationStore;
import io.github.iy88.project2.http.ApiSecurity;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;

import io.github.iy88.project2.redis.RedisNamespace;

import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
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
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

public final class SessionTestFixture implements AutoCloseable {
    public final UUID id = UUID.randomUUID();
    public final TestClock clock = new TestClock();
    private final String database = "i0102_" + UUID.randomUUID().toString().replace("-", "");
    private final String role = database + "_app";
    private final String namespace = database;
    private final JdbcTemplate admin;
    private final JdbcTemplate jdbc;
    private final AnnotationConfigApplicationContext context;
    private final SessionSettings settings;
    private final AccountRateLimitSettings rateLimits;
    private final AccountVerificationCrypto crypto;
    private RedisClient client;
    private StatefulRedisConnection<String, String> connection;
    public SessionRedis redis;

    public SessionTestFixture() throws IOException {
        this(false, null);
    }

    public static SessionTestFixture accountLifecycle() throws IOException {
        return new SessionTestFixture(true, null);
    }

    public static SessionTestFixture accountLifecycle(AccountAvatarStorage avatarStorage) throws IOException {
        return new SessionTestFixture(true, avatarStorage);
    }

    private SessionTestFixture(boolean accountLifecycle, AccountAvatarStorage avatarStorage) throws IOException {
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
        settings = new SessionSettings(clock, Duration.ofDays(30), Duration.ofDays(7), Duration.ofSeconds(60),
                new EntryTokenCodec(randomKey()));
        rateLimits = AccountRateLimitSettings.from(RuntimeTestProperties.environment());
        crypto = accountLifecycle ? new AccountVerificationCrypto(randomKey()) : null;
        context = new AnnotationConfigApplicationContext();
        try {
            admin.execute("CREATE DATABASE " + database);
            var migrationSource = source(server + database, username, password);
            prepareDatabase(migrationSource);
            var dataSource = source(server + database, role, appPassword);
            jdbc = new JdbcTemplate(dataSource);
            client = RedisClient.create(cache.getProperty("REDIS_URL"));
            connection = client.connect();
            redis = new SessionRedis(connection, namespace);
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("session-it", Map.of(
                    "spring.flyway.enabled", "false", "spring.jpa.hibernate.ddl-auto", "none")));
            context.registerBean(PGSimpleDataSource.class, () -> dataSource);
            context.register(JpaTestConfiguration.class, SessionGuardStore.class, AccountVerificationRepository.class,
                    JpaRuntimeStateStore.class, PostgresOutboxNotification.class, JpaOutboxStore.class);
            if (accountLifecycle) {
                registerAccountLifecycle(avatarStorage);
            }
            context.refresh();
        } catch (RuntimeException failure) {
            if (connection != null) {
                connection.close();
                connection = null;
            }
            if (client != null) {
                client.shutdown();
                client = null;
            }
            context.close();
            dropDatabase();
            throw failure;
        }
    }

    private void registerAccountLifecycle(AccountAvatarStorage avatarStorage) {
        context.registerBean(SessionRedis.class, () -> redis);
        context.registerBean(SessionSettings.class, () -> settings);
            context.registerBean(AccountRateLimitSettings.class, () -> rateLimits);
        context.registerBean(AccountVerificationSettings.class,
                () -> new AccountVerificationSettings(Duration.ofDays(1), Duration.ofMinutes(10), Duration.ofDays(1)));
        context.registerBean(AccountVerificationCrypto.class, () -> crypto);
        context.register(LifecycleAccountIdentity.class, SessionAccessAdapter.class, ApiSecurity.class,
                AccountLifecycleRepository.class, AccountIdentityEvents.class, TeacherApplicationRepository.class,
                AdminAccountRepository.class, TeacherApplications.class, AccountEnrollment.class,
                AccountSessionService.class, AccountSessionRevocation.class, AccountVerificationStore.class,
                AccountVerificationOutbox.class, AccountLifecycleTestConfiguration.class,
                AccountLifecycleSecurityController.class, OwnAccountProfile.class, AvatarUploads.class,
                AccountAvatarCleanupRepository.class, AccountAvatarCleanupTasks.class, AccountAvatarCleanup.class);
        context.registerBean(AccountAvatarStorage.class,
                () -> avatarStorage != null ? avatarStorage : new UnusedAvatarStorage());
    }

    private static final class UnusedAvatarStorage implements AccountAvatarStorage {
        @Override
        public SignedUpload signUpload(String objectKey, String mediaType, int sizeBytes, Instant expiresAt) {
            throw new AssertionError("Avatar storage is not configured for this fixture");
        }

        @Override
        public String signRead(String objectKey, Instant expiresAt) {
            throw new AssertionError("Avatar storage is not configured for this fixture");
        }

        @Override
        public byte[] readBounded(String objectKey, int readLimit) {
            throw new AssertionError("Avatar storage is not configured for this fixture");
        }

        @Override
        public void putPng(String objectKey, byte[] content) {
            throw new AssertionError("Avatar storage is not configured for this fixture");
        }

        @Override
        public void delete(String objectKey) {
            throw new AssertionError("Avatar storage is not configured for this fixture");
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
        owner.execute("GRANT SELECT, UPDATE ON public.async_runtime_state TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE ON public.async_outbox TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE ON public.account TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON public.session_guard, public.session_revocation TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON public.account_email_verification, "
                + "public.account_security_request, public.account_security_audit TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE ON public.account_invitation, "
                + "public.teacher_qualification_application, public.identity_change, "
                + "public.identity_change_delivery TO " + role);
        owner.execute("GRANT SELECT ON public.llm_quota_policy, public.account_llm_quota_state, "
                + "public.account_llm_quota_window, public.account_llm_budget_reservation, "
                + "public.account_llm_quota_consumption TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE ON public.event_consumer_receipt TO " + role);
        owner.execute("GRANT SELECT, INSERT, UPDATE, DELETE ON public.account_avatar_upload, "
                + "public.account_avatar_cleanup TO " + role);
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    public PlatformTransactionManager transactions() {
        return context.getBean(PlatformTransactionManager.class);
    }

    public SessionGuardStore guards() {
        return context.getBean(SessionGuardStore.class);
    }

    public <T> T bean(Class<T> type) {
        return context.getBean(type);
    }

    public SessionSettings settings() {
        return settings;
    }

    public AccountVerificationCrypto crypto() {
        if (crypto == null) {
            throw new IllegalStateException("Account lifecycle beans were not requested");
        }
        return crypto;
    }

    public AccountSessionService service(SessionRedis cache, AccountSessionIdentity account) {
        return new AccountSessionService(account, context.getBean(SessionGuardStore.class), cache, settings(),
                rateLimits, context.getBean(PlatformTransactionManager.class));
    }

    public int count(String table) {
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
            if (connection != null) {
                new RedisNamespace(connection.sync(), namespace).clearNamespace();
            }
        } finally {
            try {
                if (connection != null) {
                    connection.close();
                }
                if (client != null) {
                    client.shutdown();
                }
            } finally {
                context.close();
                dropDatabase();
            }
        }
    }

    private static String randomKey() {
        byte[] bytes = new byte[32];
        new SecureRandom().nextBytes(bytes);
        return Base64.getUrlEncoder().encodeToString(bytes);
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

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @EntityScan(basePackages = {"io.github.iy88.project2.account", "io.github.iy88.project2.postgresql"})
    static class JpaTestConfiguration { }

    public static final class TestClock extends Clock {
        private volatile Instant now = Instant.parse("2026-12-07T10:00:00Z");

        public void tick(Duration interval) {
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
