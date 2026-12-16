package io.github.iy88.project2.statistics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.LearningPorts;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Verifies the durable material-open projection against a disposable PostgreSQL database. The
 * scheduled production polling entry is driven by Spring scheduling against an explicit committed
 * feed test fixture; the real HTTP/OSS material provider belongs to the material integration PR.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class MaterialOpenProjectionIT {

    @Test
    void scheduledPollingPersistsCursorRetriesRollbackReplaysAndResumesAfterRestart() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_p98_material_" + suffix;
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            adminJdbc.execute("CREATE DATABASE " + database);
            var source = admin.source(database);
            assertThat(migrate(source)).isPositive();
            var jdbc = new JdbcTemplate(source);
            assertThat(cursor(jdbc)).isNull();

            var feed = new CommittedFeedFixture();
            UUID student = UUID.randomUUID();
            var first = materialOpen(student);
            var second = materialOpen(student);
            feed.commit(first);
            feed.commit(second);

            try (var context = scheduledContext(source, feed)) {
                await("initial committed page projected", () ->
                        materialOpenCount(jdbc) == 2 && "seq-2".equals(cursor(jdbc)));
                assertThat(feed.readCursors().getFirst()).isNull();

                await("empty page polled without resetting cursor", () -> feed.readCursors().size() >= 3);
                assertThat(feed.readCursors().get(1)).isEqualTo("seq-2");
                var statistics = context.getBean(LearningStatistics.class);
                assertThat(materialVisits(statistics)).isEqualTo(2);
                assertThat(cursor(jdbc)).isEqualTo("seq-2");
                assertThat(materialOpenCount(jdbc)).isEqualTo(2);

                var third = materialOpen(student);
                feed.commit(third);
                feed.commit(first);
                await("replayed event ignored and cursor advanced", () ->
                        materialOpenCount(jdbc) == 3 && "seq-4".equals(cursor(jdbc)));
                assertThat(eventCount(jdbc, first.eventId())).isEqualTo(1);
                assertThat(eventCount(jdbc, third.eventId())).isEqualTo(1);
                assertThat(materialVisits(statistics)).isEqualTo(3);

                installTransientCheckpointFault(jdbc);
                var fourth = materialOpen(student);
                feed.commit(fourth);
                await("faulted checkpoint update attempted", () -> faultAttempts(jdbc) >= 1);
                assertThat(cursor(jdbc)).isEqualTo("seq-4");
                assertThat(materialOpenCount(jdbc)).isEqualTo(3);
                assertThat(eventCount(jdbc, fourth.eventId())).isZero();

                jdbc.update("UPDATE public.test_projection_fault SET fail = false");
                await("rolled back batch retried from persisted cursor", () ->
                        materialOpenCount(jdbc) == 4 && "seq-5".equals(cursor(jdbc)));
                assertThat(eventCount(jdbc, fourth.eventId())).isEqualTo(1);
                removeTransientCheckpointFault(jdbc);
            }

            var sixth = materialOpen(student);
            feed.clearReadCursors();
            feed.commit(sixth);
            try (var restarted = scheduledContext(source, feed)) {
                await("restart resumes from persisted cursor", () ->
                        materialOpenCount(jdbc) == 5 && "seq-6".equals(cursor(jdbc)));
                assertThat(feed.readCursors().getFirst()).isEqualTo("seq-5");
                assertThat(eventCount(jdbc, sixth.eventId())).isEqualTo(1);
                assertThat(materialVisits(restarted.getBean(LearningStatistics.class))).isEqualTo(5);
            }

            jdbc.execute("TRUNCATE TABLE public.material_open_projection, public.material_open_projection_checkpoint");
            feed.reset();
            var afterReset = materialOpen(student);
            feed.commit(afterReset);
            try (var afterResetContext = scheduledContext(source, feed)) {
                await("reset recreates null checkpoint and reprocesses new feed", () ->
                        materialOpenCount(jdbc) == 1 && "seq-1".equals(cursor(jdbc)));
                assertThat(feed.readCursors().getFirst()).isNull();
                assertThat(eventCount(jdbc, afterReset.eventId())).isEqualTo(1);
                assertThat(materialVisits(afterResetContext.getBean(LearningStatistics.class))).isEqualTo(1);
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    @Test
    void committedWriteEventProjectsAsynchronouslyAndRollbackDoesNotWake() throws Exception {
        var admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String database = "sk_p98_material_event_" + suffix;
        var adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        try {
            adminJdbc.execute("CREATE DATABASE " + database);
            var source = admin.source(database);
            assertThat(migrate(source)).isPositive();
            var jdbc = new JdbcTemplate(source);
            var feed = new CommittedFeedFixture();
            UUID student = UUID.randomUUID();

            try (var context = eventContext(source, feed)) {
                var transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));

                assertThatThrownBy(() -> transactions.executeWithoutResult(status -> {
                    context.publishEvent(new LearningPorts.MaterialOpenWritten());
                    throw new IllegalStateException("rollback event");
                })).isInstanceOf(IllegalStateException.class);
                Thread.sleep(250);
                assertThat(feed.readInvocationCount())
                        .as("rolled-back transaction must not invoke projection reads").isZero();
                assertThat(feed.readThreads()).isEmpty();
                assertThat(materialOpenCount(jdbc)).isZero();
                assertThat(cursor(jdbc)).isNull();

                var first = materialOpen(student);
                transactions.executeWithoutResult(status -> {
                    feed.commit(first);
                    context.publishEvent(new LearningPorts.MaterialOpenWritten());
                    assertThat(feed.readInvocationCount())
                            .as("listener must wait for the committing transaction").isZero();
                });
                await("committed write event projects asynchronously", () ->
                        materialOpenCount(jdbc) == 1 && "seq-1".equals(cursor(jdbc))
                                && feed.readInvocationCount() >= 2);
                assertThat(feed.readThreads()).isNotEmpty()
                        .allMatch(thread -> thread.startsWith("material-open-projection-"));
                assertThat(feed.readThreads()).doesNotContain(Thread.currentThread().getName());
                assertThat(eventCount(jdbc, first.eventId())).isEqualTo(1);

                int readsAfterFirst = feed.readInvocationCount();
                transactions.executeWithoutResult(status -> {
                    feed.commit(first);
                    context.publishEvent(new LearningPorts.MaterialOpenWritten());
                });
                await("replayed committed event adds no duplicate", () ->
                        materialOpenCount(jdbc) == 1 && "seq-2".equals(cursor(jdbc))
                                && feed.readInvocationCount() > readsAfterFirst);
                assertThat(eventCount(jdbc, first.eventId())).isEqualTo(1);
                assertThat(materialVisits(context.getBean(LearningStatistics.class))).isEqualTo(1);
            }
        } finally {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    private static void installTransientCheckpointFault(JdbcTemplate jdbc) {
        jdbc.execute("""
                CREATE TABLE public.test_projection_fault (
                    singleton boolean PRIMARY KEY CHECK (singleton),
                    fail boolean NOT NULL
                )
                """);
        jdbc.update("INSERT INTO public.test_projection_fault (singleton, fail) VALUES (true, true)");
        jdbc.execute("CREATE SEQUENCE public.test_projection_attempt_seq");
        jdbc.execute("""
                CREATE FUNCTION public.test_projection_fail() RETURNS trigger AS $$
                BEGIN
                    IF (SELECT fail FROM public.test_projection_fault WHERE singleton) THEN
                        PERFORM nextval('public.test_projection_attempt_seq');
                        RAISE EXCEPTION 'transient projection failure';
                    END IF;
                    RETURN NEW;
                END;
                $$ LANGUAGE plpgsql
                """);
        jdbc.execute("""
                CREATE TRIGGER test_projection_fail_before_update
                BEFORE UPDATE ON public.material_open_projection_checkpoint
                FOR EACH ROW EXECUTE FUNCTION public.test_projection_fail()
                """);
    }

    private static void removeTransientCheckpointFault(JdbcTemplate jdbc) {
        jdbc.execute("""
                DROP TRIGGER test_projection_fail_before_update ON public.material_open_projection_checkpoint
                """);
        jdbc.execute("DROP FUNCTION public.test_projection_fail()");
        jdbc.execute("DROP TABLE public.test_projection_fault");
        jdbc.execute("DROP SEQUENCE public.test_projection_attempt_seq");
    }

    private static long faultAttempts(JdbcTemplate jdbc) {
        Long attempts = jdbc.queryForObject("""
                SELECT CASE WHEN is_called THEN last_value ELSE 0 END
                FROM public.test_projection_attempt_seq
                """, Long.class);
        return attempts == null ? 0 : attempts;
    }

    private static LearningPorts.MaterialOpen materialOpen(UUID student) {
        return new LearningPorts.MaterialOpen(UUID.randomUUID(), UUID.randomUUID(), student,
                LearningPorts.ActorRole.STUDENT, true, Instant.now(), UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), LearningPorts.MaterialSource.DIRECT_LINK, null, null, null);
    }

    private static long materialVisits(LearningStatistics statistics) {
        Instant upper = Instant.now().plusSeconds(60);
        return statistics.overview(upper.minus(1, ChronoUnit.HOURS), upper).materialVisits();
    }

    private static int materialOpenCount(JdbcTemplate jdbc) {
        Integer count = jdbc.queryForObject("SELECT count(*) FROM public.material_open_projection", Integer.class);
        return count == null ? 0 : count;
    }

    private static int eventCount(JdbcTemplate jdbc, UUID eventId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM public.material_open_projection WHERE event_id = ?", Integer.class, eventId);
        return count == null ? 0 : count;
    }

    private static String cursor(JdbcTemplate jdbc) {
        var rows = jdbc.queryForList("""
                SELECT material_open_feed_cursor
                FROM public.material_open_projection_checkpoint
                WHERE checkpoint_id = 1
                """, String.class);
        return rows.isEmpty() ? null : rows.getFirst();
    }

    private static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(25);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for " + description, failure);
            }
        }
        throw new AssertionError("Timed out waiting for " + description);
    }

    private static AnnotationConfigApplicationContext scheduledContext(PGSimpleDataSource source,
            LearningPorts.MaterialOpenFacts facts) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("material-projection-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false",
                "MATERIAL_OPEN_PROJECTION_RECOVERY_INTERVAL_MS", "100")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(LearningPorts.MaterialOpenFacts.class, () -> facts);
        context.register(ScheduledJpaIntegrationConfiguration.class, MaterialOpenProjectionConfiguration.class,
                LearningRepository.class, LearningStatistics.class, MaterialOpenProjector.class,
                MaterialOpenProjectionWorker.class, MaterialOpenProjectionListener.class,
                MaterialOpenProjectionScheduler.class);
        context.refresh();
        return context;
    }

    private static AnnotationConfigApplicationContext eventContext(PGSimpleDataSource source,
            LearningPorts.MaterialOpenFacts facts) {
        var context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("material-projection-event-it",
                Map.of(
                        "spring.flyway.enabled", "false",
                        "spring.jpa.hibernate.ddl-auto", "none",
                        "spring.jpa.open-in-view", "false",
                        // Recovery is disabled for the event test; only committed write hints project facts.
                        "MATERIAL_OPEN_PROJECTION_RECOVERY_INTERVAL_MS", "3600000")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(LearningPorts.MaterialOpenFacts.class, () -> facts);
        context.register(EventJpaIntegrationConfiguration.class, MaterialOpenProjectionConfiguration.class,
                LearningRepository.class, LearningStatistics.class, MaterialOpenProjector.class,
                MaterialOpenProjectionWorker.class, MaterialOpenProjectionListener.class);
        context.refresh();
        return context;
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableScheduling
    @EntityScan(basePackages = "io.github.iy88.project2.statistics")
    static class ScheduledJpaIntegrationConfiguration {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = "io.github.iy88.project2.statistics")
    static class EventJpaIntegrationConfiguration {
    }

    private static int migrate(PGSimpleDataSource source) {
        return Flyway.configure().dataSource(source).defaultSchema("public").load().migrate()
                .migrationsExecuted;
    }

    /**
     * Explicit committed-feed source fixture. The cursor is opaque to production code and encodes
     * the last committed sequence for this fixture; every nonempty page returns it, including the
     * terminal short page, while an empty page returns null.
     */
    private static final class CommittedFeedFixture implements LearningPorts.MaterialOpenFacts {
        private final List<Committed> committed = new ArrayList<>();
        private final List<String> readCursors = new ArrayList<>();
        private final List<String> readThreads = new ArrayList<>();
        private int readInvocations;
        private long nextSequence = 1;

        synchronized long commit(LearningPorts.MaterialOpen fact) {
            long sequence = nextSequence++;
            committed.add(new Committed(sequence, fact));
            return sequence;
        }

        synchronized void reset() {
            committed.clear();
            readCursors.clear();
            readThreads.clear();
            readInvocations = 0;
            nextSequence = 1;
        }

        synchronized void clearReadCursors() {
            readCursors.clear();
        }

        synchronized List<String> readCursors() {
            return new ArrayList<>(readCursors);
        }

        synchronized int readInvocationCount() {
            return readInvocations;
        }

        synchronized List<String> readThreads() {
            return new ArrayList<>(readThreads);
        }

        @Override
        public synchronized LearningPorts.MaterialOpenPage readCommitted(String cursor, int limit) {
            readInvocations++;
            readCursors.add(cursor);
            readThreads.add(Thread.currentThread().getName());
            long after = decode(cursor);
            List<Committed> page = committed.stream().filter(item -> item.sequence() > after)
                    .sorted(java.util.Comparator.comparingLong(Committed::sequence)).limit(limit).toList();
            if (page.isEmpty()) {
                return new LearningPorts.MaterialOpenPage(List.of(), null);
            }
            long lastSequence = page.getLast().sequence();
            return new LearningPorts.MaterialOpenPage(
                    page.stream().map(Committed::fact).toList(), "seq-" + lastSequence);
        }

        private static long decode(String cursor) {
            if (cursor == null) {
                return 0;
            }
            if (!cursor.startsWith("seq-")) {
                throw new IllegalStateException("Unexpected feed fixture cursor: " + cursor);
            }
            return Long.parseLong(cursor.substring(4));
        }
    }

    private record Committed(long sequence, LearningPorts.MaterialOpen fact) {
    }

    private record AdminSettings(String url, String username, String password) {

        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"),
                    required(properties, "DATABASE_USERNAME"),
                    required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            int slash = url.lastIndexOf('/');
            var source = new PGSimpleDataSource();
            source.setUrl(url.substring(0, slash + 1) + targetDatabase);
            source.setUser(username);
            source.setPassword(password);
            return source;
        }

        private static String required(Properties properties, String key) {
            String value = properties.getProperty(key);
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(key + " is required");
            }
            return value;
        }
    }
}
