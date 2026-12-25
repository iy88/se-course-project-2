package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.qa.QaGenerationOptions;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Real PostgreSQL coverage for QA baseline raw output message storage, immutability triggers, concurrent
 * open, call output binding and failure-prefix or no-output terminal handling.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class JpaOutputMessageStoreIT {
    private JdbcTemplate adminJdbc;
    private JdbcTemplate jdbc;
    private String database;
    private AnnotationConfigApplicationContext context;
    private JpaOutputMessageStore store;
    private TransactionTemplate transactions;

    @BeforeEach
    void setUp() throws Exception {
        AdminSettings admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        database = "sk_i03_output_store_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        PGSimpleDataSource source = admin.source(database);
        Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
        jdbc = new JdbcTemplate(source);
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-output-it", Map.of(
                        "spring.flyway.enabled", "false",
                        "spring.jpa.hibernate.ddl-auto", "none",
                        "spring.jpa.open-in-view", "false",
                        "spring.jpa.database-platform",
                        "org.hibernate.dialect.PostgreSQLDialect",
                        "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.register(JpaConfiguration.class);
        context.refresh();
        EntityManagerFactory factory = context.getBean(EntityManagerFactory.class);
        EntityManager entityManager = SharedEntityManagerCreator.createSharedEntityManager(factory);
        store = new JpaOutputMessageStore(entityManager);
        transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    }

    @AfterEach
    void tearDown() {
        if (context != null) {
            context.close();
        }
        if (adminJdbc != null && database != null) {
            adminJdbc.execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
        }
    }

    @Test
    void opensSingleMessageWithFrozenSourceAndRejectsIdentityCollisions() {
        AnswerFixture fixture = seedAnswer();
        UUID answer = fixture.answerVersionId();
        assertThat(open(answer)).isEqualTo(answer);
        assertThat(open(answer)).isEqualTo(answer);
        assertThat(messageCount(answer)).isOne();
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT message_id, role, message_status, content, thinking, source,
                       source_version_id, answer_version_id, sealed_at
                FROM public.qa_llm_message WHERE message_id = ?
                """, answer);
        assertThat(row.get("message_id")).isEqualTo(answer);
        assertThat(row.get("role")).isEqualTo("ASSISTANT");
        assertThat(row.get("message_status")).isEqualTo("PREPARING");
        assertThat(row.get("content")).isEqualTo("");
        assertThat(row.get("thinking")).isNull();
        assertThat(row.get("source")).isEqualTo("ASSISTANT_OUTPUT");
        assertThat(row.get("source_version_id")).isNull();
        assertThat(row.get("answer_version_id")).isEqualTo(answer);
        assertThat(row.get("sealed_at")).isNull();
        assertThatThrownBy(() -> transactions.execute(status ->
                store.openOutputMessageInTx(null)))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.INVALID_REQUEST));

        AnswerFixture planCollision = seedAnswer();
        UUID planId = planCollision.answerVersionId();
        jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, source)
                VALUES (?, 'ASSISTANT', 'PREPARING', '', 'PLAN_OUTPUT')
                """, planId);
        assertThatThrownBy(() -> open(planId))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        assertThat(jdbc.queryForObject("SELECT source FROM public.qa_llm_message "
                + "WHERE message_id = ?", String.class, planId)).isEqualTo("PLAN_OUTPUT");

        AnswerFixture otherCollision = seedAnswer();
        UUID otherAnswer = otherCollision.answerVersionId();
        UUID existingId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, source, answer_version_id)
                VALUES (?, 'ASSISTANT', 'PREPARING', '', 'ASSISTANT_OUTPUT', ?)
                """, existingId, otherAnswer);
        assertThatThrownBy(() -> open(otherAnswer))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        assertThat(jdbc.queryForObject("SELECT message_id FROM public.qa_llm_message "
                + "WHERE answer_version_id = ?", UUID.class, otherAnswer)).isEqualTo(existingId);
    }

    @Test
    void appendsChannelsSealsCompletedAndEnforcesDatabaseGuards() {
        UUID answer = seedAnswer().answerVersionId();
        UUID message = open(answer);
        append(message, StreamEvents.CHANNEL_THINKING, "先核对\r\n条件");
        assertThat(jdbc.queryForMap("SELECT message_status, content, thinking "
                + "FROM public.qa_llm_message WHERE message_id = ?", message))
                .containsEntry("message_status", "STREAMING")
                .containsEntry("content", "")
                .containsEntry("thinking", "先核对\r\n条件");
        append(message, StreamEvents.CHANNEL_CONTENT, "正文半行");
        append(message, StreamEvents.CHANNEL_CONTENT, "，续写");
        Map<String, Object> streaming = jdbc.queryForMap("""
                SELECT message_status, content, thinking
                FROM public.qa_llm_message WHERE message_id = ?
                """, message);
        assertThat(streaming.get("message_status")).isEqualTo("STREAMING");
        assertThat(streaming.get("content")).isEqualTo("正文半行，续写");
        assertThat(streaming.get("thinking")).isEqualTo("先核对\r\n条件");

        assertThatThrownBy(() -> append(message, StreamEvents.CHANNEL_CONTENT, ""))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThatThrownBy(() -> append(message, "OTHER", "x"))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThatThrownBy(() -> seal(message, "UNKNOWN"))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.INVALID_REQUEST));

        seal(message, "COMPLETED");
        Map<String, Object> sealed = jdbc.queryForMap("""
                SELECT message_status, content, thinking, sealed_at
                FROM public.qa_llm_message WHERE message_id = ?
                """, message);
        assertThat(sealed.get("message_status")).isEqualTo("COMPLETED");
        assertThat(sealed.get("content")).isEqualTo("正文半行，续写");
        assertThat(sealed.get("thinking")).isEqualTo("先核对\r\n条件");
        assertThat(sealed.get("sealed_at")).isNotNull();
        seal(message, "COMPLETED");
        assertThatThrownBy(() -> seal(message, "FAILED"))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        assertThatThrownBy(() -> append(message, StreamEvents.CHANNEL_CONTENT, "late"))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.STALE_GENERATION));
        assertThatThrownBy(() -> append(UUID.randomUUID(), StreamEvents.CHANNEL_CONTENT, "x"))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.STALE_GENERATION));
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.qa_llm_message SET content = content || 'x' WHERE message_id = ?",
                message)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "DELETE FROM public.qa_llm_message WHERE message_id = ?", message))
                .isInstanceOf(DataAccessException.class);
    }

    @Test
    void enforcesAppendOnlyTraceSafeAndOwnershipGuards() {
        UUID answer = seedAnswer().answerVersionId();
        UUID message = open(answer);
        append(message, StreamEvents.CHANNEL_THINKING, "思考");
        append(message, StreamEvents.CHANNEL_CONTENT, "正文");
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.qa_llm_message SET content = '' WHERE message_id = ?", message))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.qa_llm_message SET thinking = NULL WHERE message_id = ?", message))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.qa_llm_message SET source = 'PLAN_OUTPUT' WHERE message_id = ?",
                message)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> transactions.executeWithoutResult(status ->
                store.appendChannelInTx(message, StreamEvents.CHANNEL_CONTENT,
                        "data:image/png;base64,AAAA"))).isInstanceOf(RuntimeException.class);
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT message_status, content, thinking
                FROM public.qa_llm_message WHERE message_id = ?
                """, message);
        assertThat(row.get("message_status")).isEqualTo("STREAMING");
        assertThat(row.get("content")).isEqualTo("正文");
        assertThat(row.get("thinking")).isEqualTo("思考");
    }

    @Test
    void sealsFailedPrefixAndLeavesNoOutputUntouched() {
        UUID answer = seedAnswer().answerVersionId();
        UUID message = open(answer);
        append(message, StreamEvents.CHANNEL_THINKING, "思考前缀");
        append(message, StreamEvents.CHANNEL_CONTENT, "半行正文");
        seal(message, "FAILED");
        Map<String, Object> row = jdbc.queryForMap("""
                SELECT message_status, content, thinking, sealed_at
                FROM public.qa_llm_message WHERE message_id = ?
                """, message);
        assertThat(row.get("message_status")).isEqualTo("FAILED");
        assertThat(row.get("content")).isEqualTo("半行正文");
        assertThat(row.get("thinking")).isEqualTo("思考前缀");
        assertThat(row.get("sealed_at")).isNotNull();
        seal(message, "FAILED");
        assertThatThrownBy(() -> seal(message, "COMPLETED"))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        assertThatThrownBy(() -> append(message, StreamEvents.CHANNEL_CONTENT, "late"))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.STALE_GENERATION));
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.qa_llm_message SET content = 'changed' WHERE message_id = ?",
                message)).isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "DELETE FROM public.qa_llm_message WHERE message_id = ?", message))
                .isInstanceOf(DataAccessException.class);

        UUID noOutput = seedAnswer().answerVersionId();
        seal(noOutput, "FAILED");
        assertThatThrownBy(() -> seal(noOutput, "COMPLETED"))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(failure.code())
                        .isEqualTo(StreamException.Code.TERMINAL_CONFLICT));
        assertThat(messageCount(noOutput)).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM public.qa_llm_message WHERE answer_version_id = ?",
                Integer.class, noOutput)).isZero();
    }

    @Test
    void bindsCallOutputToMatchingGenerationAnswerOnly() {
        CallFixture fixture = seedCallGraph(seedAnswer());
        UUID answer = fixture.answer().answerVersionId();
        UUID message = open(answer);
        append(message, StreamEvents.CHANNEL_CONTENT, "完整正文");
        seal(message, "COMPLETED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_call", Integer.class))
                .isZero();

        Timestamp boundAt = Timestamp.from(Instant.now());
        jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_message_id,
                     output_status, output_bound_at)
                VALUES (?, ?, 'GENERATE', 'SENT', ?, 'COMPLETE', ?)
                """, fixture.callId(), fixture.generationId(), message, boundAt);
        assertThat(jdbc.queryForMap("""
                SELECT output_message_id, output_status FROM public.qa_llm_call
                WHERE call_id = ?
                """, fixture.callId()))
                .containsEntry("output_message_id", message)
                .containsEntry("output_status", "COMPLETE");

        UUID secondCall = UUID.randomUUID();
        seedAttempt(secondCall, fixture.taskId(), fixture.itemId(), answer);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_message_id,
                     output_status, output_bound_at)
                VALUES (?, ?, 'GENERATE', 'SENT', ?, 'PARTIAL', ?)
                """, secondCall, fixture.generationId(), message, boundAt))
                .isInstanceOf(DataAccessException.class);

        CallFixture other = seedCallGraph(seedAnswer());
        UUID otherMessage = open(other.answer().answerVersionId());
        append(otherMessage, StreamEvents.CHANNEL_CONTENT, "另一个回答");
        seal(otherMessage, "COMPLETED");
        UUID mismatchedCall = UUID.randomUUID();
        seedAttempt(mismatchedCall, fixture.taskId(), fixture.itemId(), answer);
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_message_id,
                     output_status, output_bound_at)
                VALUES (?, ?, 'GENERATE', 'SENT', ?, 'PARTIAL', ?)
                """, mismatchedCall, fixture.generationId(), otherMessage, boundAt))
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_call", Integer.class))
                .isOne();
    }

    @Test
    void failedPrefixBindsPartialButRejectsCompleteAndUnsealedComplete() {
        CallFixture fixture = seedCallGraph(seedAnswer());
        UUID answer = fixture.answer().answerVersionId();
        UUID message = open(answer);
        append(message, StreamEvents.CHANNEL_THINKING, "思考前缀");
        append(message, StreamEvents.CHANNEL_CONTENT, "半行正文");
        Timestamp boundAt = Timestamp.from(Instant.now());
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_message_id,
                     output_status, output_bound_at)
                VALUES (?, ?, 'GENERATE', 'SENT', ?, 'COMPLETE', ?)
                """, fixture.callId(), fixture.generationId(), message, boundAt))
                .isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.qa_llm_call WHERE call_id = ?",
                Integer.class, fixture.callId())).isZero();

        seal(message, "FAILED");
        jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_message_id,
                     output_status, output_bound_at)
                VALUES (?, ?, 'GENERATE', 'SENT', ?, 'PARTIAL', ?)
                """, fixture.callId(), fixture.generationId(), message, boundAt);
        assertThat(jdbc.queryForObject("SELECT output_status FROM public.qa_llm_call "
                + "WHERE call_id = ?", String.class, fixture.callId())).isEqualTo("PARTIAL");
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE public.qa_llm_call
                SET output_status = 'COMPLETE',
                    updated_at = GREATEST(clock_timestamp(), updated_at)
                WHERE call_id = ?
                """, fixture.callId())).isInstanceOf(DataAccessException.class);
        assertThat(jdbc.queryForObject("SELECT output_status FROM public.qa_llm_call "
                + "WHERE call_id = ?", String.class, fixture.callId())).isEqualTo("PARTIAL");
        assertThat(jdbc.queryForObject("SELECT message_status FROM public.qa_llm_message "
                + "WHERE message_id = ?", String.class, message)).isEqualTo("FAILED");
    }

    @Test
    void concurrentOpensConvergeOnSingleAnswerMessage() throws Exception {
        UUID answer = seedAnswer().answerVersionId();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch firstOpened = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        try {
            Future<UUID> first = pool.submit(() -> {
                try {
                    return transactions.execute(status -> {
                        UUID id = store.openOutputMessageInTx(answer);
                        firstOpened.countDown();
                        await(releaseFirst);
                        return id;
                    });
                } catch (RuntimeException failure) {
                    firstOpened.countDown();
                    throw failure;
                }
            });
            assertThat(firstOpened.await(10, TimeUnit.SECONDS)).isTrue();
            Future<UUID> second = pool.submit(() -> transactions.execute(status ->
                    store.openOutputMessageInTx(answer)));
            assertThat(waitForBlockedOpen()).isTrue();
            releaseFirst.countDown();
            assertThat(first.get(10, TimeUnit.SECONDS)).isEqualTo(answer);
            assertThat(second.get(10, TimeUnit.SECONDS)).isEqualTo(answer);
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
        assertThat(messageCount(answer)).isOne();
        assertThat(jdbc.queryForObject("SELECT source FROM public.qa_llm_message "
                + "WHERE message_id = ?", String.class, answer)).isEqualTo("ASSISTANT_OUTPUT");
    }

    private UUID open(UUID answerVersionId) {
        return transactions.execute(status ->
                store.openOutputMessageInTx(answerVersionId));
    }

    private void append(UUID messageId, String channel, String text) {
        transactions.executeWithoutResult(status ->
                store.appendChannelInTx(messageId, channel, text));
    }

    private void seal(UUID messageId, String state) {
        transactions.executeWithoutResult(status ->
                store.sealOutputMessageInTx(messageId, state));
    }

    private int messageCount(UUID answerVersionId) {
        Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM public.qa_llm_message WHERE answer_version_id = ?",
                Integer.class, answerVersionId);
        return count == null ? 0 : count;
    }

    private boolean waitForBlockedOpen() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbc.queryForObject("""
                    SELECT count(*) FROM pg_locks l
                    JOIN pg_stat_activity a ON a.pid = l.pid
                    WHERE NOT l.granted AND a.datname = current_database()
                    """, Integer.class);
            if (waiting != null && waiting > 0) {
                return true;
            }
            Thread.sleep(20);
        }
        return false;
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("timed out waiting for latch");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting", interrupted);
        }
    }

    private AnswerFixture seedAnswer() {
        UUID sessionId = UUID.randomUUID();
        UUID questionVersionId = UUID.randomUUID();
        UUID answerVersionId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', jsonb_build_object('type','DIRECT','titleSnapshots','{}'::jsonb))
                """, sessionId, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO public.qa_question_version
                    (id, session_id, question_id, version_no, prompt_markdown)
                VALUES (?, ?, ?, 1, 'question')
                """, questionVersionId, sessionId, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO public.qa_answer_version
                    (id, session_id, question_version_id, version_no, state)
                VALUES (?, ?, ?, 1, 'QUEUED')
                """, answerVersionId, sessionId, questionVersionId);
        return new AnswerFixture(sessionId, questionVersionId, answerVersionId);
    }

    private CallFixture seedCallGraph(AnswerFixture answer) {
        Instant now = Instant.now();
        UUID generationId = UUID.randomUUID();
        UUID taskId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID streamAttemptId = UUID.randomUUID();
        var options = QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                QaGenerationOptions.Policy.dashScopeVerified());
        jdbc.update("""
                INSERT INTO public.qa_generation
                    (id, session_id, question_version_id, answer_version_id, actor_id,
                     access_level, request_id, payload_hash, state, stage, generation_deadline,
                     accepted_at, stream_attempt_id, stream_producer_execution_epoch,
                     requested_query_rewrite_enabled, effective_query_rewrite_enabled,
                     effective_thinking_level, options_version, options_fingerprint)
                VALUES (?, ?, ?, ?, ?, 'STUDENT', ?, 'hash', 'QUEUED', 'ACCEPTED', ?, ?, ?, 1,
                     false, false, 'MEDIUM', ?, ?)
                """, generationId, answer.sessionId(), answer.questionVersionId(),
                answer.answerVersionId(), UUID.randomUUID(), UUID.randomUUID(),
                Timestamp.from(now.plusSeconds(300)), Timestamp.from(now), streamAttemptId,
                options.version(), options.fingerprint());
        jdbc.update("""
                INSERT INTO public.model_task
                    (id, caller, request_id, business_ref, operation, stage, provider, model,
                     state, deadline, payload_hash)
                VALUES (?, ?, ?, ?, 'GENERATION', 'GENERATE', 'fake', 'fake', 'QUEUED', ?, 'hash')
                """, taskId, "qa-it-" + taskId, UUID.randomUUID(), taskId.toString(),
                Timestamp.from(now.plusSeconds(300)));
        jdbc.update("""
                INSERT INTO public.model_task_item (id, task_id, ordinal, input_ref)
                VALUES (?, ?, 0, ?)
                """, itemId, taskId, answer.answerVersionId().toString());
        seedAttempt(callId, taskId, itemId, answer.answerVersionId());
        return new CallFixture(answer, generationId, taskId, itemId, callId);
    }

    private void seedAttempt(UUID callId, UUID taskId, UUID itemId, UUID answerVersionId) {
        Instant now = Instant.now();
        jdbc.update("""
                INSERT INTO public.model_attempt
                    (call_id, provider, model, operation, purpose, started_at, sent_at, outcome,
                     task_id, item_id, answer_version_id, execution_epoch, outbound_state)
                VALUES (?, 'fake', 'fake', 'GENERATION', 'QA_GENERATION', ?, ?, 'PREPARED',
                        ?, ?, ?, 1, 'SENT')
                """, callId, Timestamp.from(now), Timestamp.from(now), taskId, itemId,
                answerVersionId);
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = "io.github.iy88.project2.qa.stream")
    static class JpaConfiguration {
    }

    private record AnswerFixture(UUID sessionId, UUID questionVersionId, UUID answerVersionId) { }

    private record CallFixture(AnswerFixture answer, UUID generationId, UUID taskId, UUID itemId,
            UUID callId) { }

    private static final class AdminSettings {
        private final String url;
        private final String username;
        private final String password;

        private AdminSettings(String url, String username, String password) {
            this.url = url;
            this.username = username;
            this.password = password;
        }

        static AdminSettings load(Path file) throws IOException {
            var properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"), required(properties, "DATABASE_USERNAME"), required(properties, "DATABASE_PASSWORD"));
        }

        private String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        private PGSimpleDataSource source(String targetDatabase) {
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
