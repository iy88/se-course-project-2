package io.github.iy88.project2.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.stream.AfterCommitStreamWake;
import io.github.iy88.project2.qa.stream.InMemoryStreamWakeHub;
import io.github.iy88.project2.qa.stream.StreamAnswerFixture;
import io.github.iy88.project2.qa.stream.StreamRepository;
import io.github.iy88.project2.qa.stream.StreamWakePublisher;
import io.lettuce.core.RedisClient;
import io.lettuce.core.api.StatefulRedisConnection;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.flywaydb.core.Flyway;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.support.TransactionTemplate;

/** Proves APP_ROLE=api publishes real post-commit Redis wakes shared with another API instance. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class ApiStreamWakeIT {
    private String database;
    private JdbcTemplate adminJdbc;
    private JdbcTemplate jdbc;
    private PGSimpleDataSource appSource;
    private SessionFactory sessionFactory;
    private RedisClient redisClient;

    @BeforeEach
    void setUp() throws Exception {
        Properties props = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty("it.dbInitEnvFile")))) {
            props.load(reader);
        }
        String adminUrl = props.getProperty("DATABASE_URL");
        database = "qa_api_wake_it_" + UUID.randomUUID().toString().replace("-", "");
        PGSimpleDataSource adminSource = new PGSimpleDataSource();
        adminSource.setUrl(adminUrl);
        adminSource.setUser(props.getProperty("DATABASE_USERNAME"));
        adminSource.setPassword(props.getProperty("DATABASE_PASSWORD"));
        adminJdbc = new JdbcTemplate(adminSource);
        adminJdbc.execute("CREATE DATABASE " + database);
        appSource = new PGSimpleDataSource();
        appSource.setUrl(adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database);
        appSource.setUser(props.getProperty("DATABASE_USERNAME"));
        appSource.setPassword(props.getProperty("DATABASE_PASSWORD"));
        Flyway.configure().dataSource(appSource).defaultSchema("public").load().migrate();
        jdbc = new JdbcTemplate(appSource);

        var config = new Configuration().addAnnotatedClass(
                Class.forName("io.github.iy88.project2.qa.stream.StreamEventEntity"));
        config.getProperties().put("hibernate.connection.datasource", appSource);
        sessionFactory = config.buildSessionFactory();
        String redisUrl = System.getenv().getOrDefault("I02_REDIS_TEST_URL", "redis://127.0.0.1:6379/0");
        redisClient = RedisClient.create(redisUrl);
    }

    @AfterEach
    void tearDown() {
        if (sessionFactory != null) {
            sessionFactory.close();
        }
        if (redisClient != null) {
            redisClient.shutdown();
        }
        if (adminJdbc != null && database != null) {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    @Test
    void apiACommitsWakeApiBWithoutPollingAndRollbackSendsNoWake() throws Exception {
        String namespace = "qa-api-wake-it-" + UUID.randomUUID();
        UUID sessionId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        StreamAnswerFixture.insert(jdbc, sessionId, UUID.randomUUID(), answerId);

        try (var apiA = context(namespace);
                var apiB = context(namespace)) {
            assertThat(apiA.getBeansOfType(StreamWakePublisher.class)).hasSize(1);
            assertThat(apiA.getBeansOfType(AfterCommitStreamWake.class)).hasSize(1);
            assertThat(apiA.getBeansOfType(QaPorts.QaEventPort.class)).hasSize(1);
            assertThat(apiA.getBeanProvider(io.github.iy88.project2.qa.stream.StreamWriter.class)
                    .getIfAvailable()).isNull();

            var hubB = apiB.getBean(InMemoryStreamWakeHub.class);
            var subscriberB = apiB.getBean(RedisStreamWakeSubscriber.class);
            subscriberB.ensureStarted();
            var committedWake = new CountDownLatch(1);
            var committedSeqs = new AtomicLong();
            try (var ignored = hubB.subscribe(sessionId, (id, seq) -> {
                committedSeqs.set(seq);
                committedWake.countDown();
            })) {
                var eventsA = apiA.getBean(QaPorts.QaEventPort.class);
                var txA = new TransactionTemplate(apiA.getBean(JpaTransactionManager.class));
                txA.executeWithoutResult(status -> {
                    eventsA.appendInTx(sessionId, answerId, "path_changed", Map.of("sessionId", sessionId));
                    assertThat(committedWake.getCount()).isOne();
                });
                assertThat(committedWake.await(3, TimeUnit.SECONDS)).isTrue();
                assertThat(committedSeqs.get()).isEqualTo(1L);

                var rolledBackWake = new CountDownLatch(1);
                try (var ignoredSecond = hubB.subscribe(sessionId, (id, seq) -> {
                    if (seq > 1) {
                        rolledBackWake.countDown();
                    }
                })) {
                    txA.executeWithoutResult(status -> {
                        eventsA.appendInTx(sessionId, answerId, "session_deleted",
                                Map.of("sessionId", sessionId));
                        status.setRollbackOnly();
                    });
                    assertThat(rolledBackWake.await(600, TimeUnit.MILLISECONDS)).isFalse();
                }
            }

            Integer persistedEvents = jdbc.queryForObject(
                    "SELECT count(*) FROM qa_stream_event WHERE session_id = ?", Integer.class, sessionId);
            assertThat(persistedEvents).isEqualTo(1);
            assertThat(hubB).isSameAs(apiB.getBean(InMemoryStreamWakeHub.class));
        }
    }

    private AnnotationConfigApplicationContext context(String namespace) {
        var context = new AnnotationConfigApplicationContext();
        var sessionManager = new JpaTransactionManager(sessionFactory);
        var entityManager = SharedEntityManagerCreator.createSharedEntityManager(sessionFactory);
        AtomicLong sequence = new AtomicLong(jdbc.queryForObject(
                "SELECT coalesce(max(seq), 0) FROM qa_stream_event", Long.class) == null ? 0L
                : jdbc.queryForObject("SELECT coalesce(max(seq), 0) FROM qa_stream_event", Long.class));
        QaPorts.QaMutationPort mutations = new QaPorts.QaMutationPort() {
            @Override
            public long nextStreamSeqInTx(UUID sid) {
                return sequence.incrementAndGet();
            }

            @Override
            public QaPorts.LockedQa lockForGeneration(UUID sessionId, UUID generationId,
                    UUID answerVersionId) {
                return null;
            }

            @Override
            public boolean lockStagePath(UUID sessionId, UUID ownerId, UUID questionId, UUID answerId) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void validateOwnerAndPath(UUID sessionId, UUID generationId, UUID answerVersionId) {
            }

            @Override
            public long completeInTx(UUID generationId, UUID answerVersionId, String terminalState,
                    String failureCode, java.time.Instant endedAt) {
                throw new UnsupportedOperationException();
            }
        };
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("api-wake", Map.ofEntries(
                Map.entry("APP_ROLE", "api"),
                Map.entry("QA_SSE_MAX_CONCURRENT_READS", "2"),
                Map.entry("QA_STREAM_BATCH_MAX_MS", "100"),
                Map.entry("QA_STREAM_BATCH_MAX_BYTES", "8192"),
                Map.entry("QA_STREAM_BATCH_MAX_ITEMS", "32"),
                Map.entry("QA_SSE_HEARTBEAT_SECONDS", "15"),
                Map.entry("QA_SSE_MAX_PENDING_BYTES", "524288"),
                Map.entry("QA_SSE_CATCHUP_LIMIT", "100"),
                Map.entry("REDIS_NAMESPACE", namespace),
                Map.entry("spring.flyway.enabled", "false"),
                Map.entry("spring.jpa.hibernate.ddl-auto", "none"))));
        context.registerBean(jakarta.persistence.EntityManager.class, () -> entityManager);
        context.registerBean(JpaTransactionManager.class, () -> sessionManager);
        context.registerBean(QaPorts.QaMutationPort.class, () -> mutations);
        context.registerBean(RedisClient.class, () -> redisClient);
        context.registerBean(StatefulRedisConnection.class, () -> redisClient.connect(),
                definition -> definition.setDestroyMethodName("close"));
        context.registerBean(MaterialSourcePorts.class, () -> mock(MaterialSourcePorts.class));
        context.register(StreamConfiguration.class);
        context.refresh();
        return context;
    }
}
