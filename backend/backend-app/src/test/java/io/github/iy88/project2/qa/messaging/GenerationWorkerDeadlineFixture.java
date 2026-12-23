package io.github.iy88.project2.qa.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.postgresql.AsyncOutboxEntity;
import io.github.iy88.project2.postgresql.AsyncRuntimeStateEntity;
import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.GenerationPayloadCodec;
import io.github.iy88.project2.qa.generation.GenerationPayloads;
import io.github.iy88.project2.qa.generation.GenerationTerminalFinalizer;
import io.github.iy88.project2.qa.generation.QaGenerationContextEntity;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import io.github.iy88.project2.qa.generation.QaGenerationRepository;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.qa.stream.StreamBatchCredentials;
import io.github.iy88.project2.qa.stream.StreamEvents;
import io.github.iy88.project2.qa.stream.StreamWriter;
import io.github.iy88.project2.rabbitmq.RabbitPublisher;
import jakarta.persistence.EntityManagerFactory;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.hibernate.cfg.Configuration;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Exercises deadline delivery with a persisted generation and committed stream batches. */
final class GenerationWorkerDeadlineFixture {
    private static final Duration TIMEOUT = Duration.ofSeconds(20);
    private static final Duration IDLE_WINDOW = Duration.ofSeconds(8);

    private GenerationWorkerDeadlineFixture() { }

    static EntityManagerFactory factory(PGSimpleDataSource source) throws ClassNotFoundException {
        var configuration = new Configuration()
                .addAnnotatedClass(AsyncOutboxEntity.class)
                .addAnnotatedClass(AsyncRuntimeStateEntity.class)
                .addAnnotatedClass(QaGenerationEntity.class)
                .addAnnotatedClass(QaGenerationContextEntity.class);
        for (String entity : new String[] {"StreamEventEntity", "StreamBatchEntity", "CitationEntity",
                "AnswerBasisEntity"}) {
            configuration.addAnnotatedClass(Class.forName("io.github.iy88.project2.qa.stream." + entity));
        }
        configuration.getProperties().put("hibernate.connection.datasource", source);
        return configuration.buildSessionFactory();
    }

    static void exercise(JdbcTemplate jdbc, GenerationWorkerChainFixture fixture,
            AnnotationConfigApplicationContext worker, QaGenerationTopology topology,
            CachingConnectionFactory publisher, UUID epoch) throws InterruptedException {
        try {
            QaGenerationEntity generation = fixture.generation();
            StreamWriter stream = worker.getBean(StreamWriter.class);
            Instant original = armInitialDeadline(jdbc, generation.id(), worker);
            append(stream, generation, 1, "Before the original deadline.");
            Instant firstReplacement = timing(jdbc, generation.id()).deadline();
            assertThat(firstReplacement).isAfter(original);
            awaitSchedule(jdbc, generation.id(), firstReplacement);

            append(stream, generation, 2, " After the original deadline.");
            Instant lastReplacement = timing(jdbc, generation.id()).deadline();
            assertThat(lastReplacement).isAfter(firstReplacement);
            redeliverObsoleteDeadline(jdbc, fixture, topology, publisher, epoch, original);
            assertThat(timing(jdbc, generation.id())).satisfies(timing -> {
                assertThat(timing.scheduled()).isEqualTo(firstReplacement);
                assertThat(timing.deadline()).isEqualTo(lastReplacement);
                assertThat(timing.state()).isEqualTo("RUNNING");
            });

            awaitSchedule(jdbc, generation.id(), lastReplacement);
            await().alias("the last Rabbit deadline finalizes stalled generation").atMost(TIMEOUT)
                    .until(() -> "FAILED".equals(timing(jdbc, generation.id()).state()));
            assertTerminal(jdbc, fixture, worker, original, firstReplacement, lastReplacement);
        } finally {
            publisher.destroy();
        }
    }

    private static Instant armInitialDeadline(JdbcTemplate jdbc, UUID id,
            AnnotationConfigApplicationContext worker) {
        Instant original = Instant.now().plusSeconds(3).truncatedTo(ChronoUnit.MILLIS);
        var outbox = worker.getBean(GenerationOutbox.class);
        var transactions = new TransactionTemplate(worker.getBean(PlatformTransactionManager.class));
        transactions.executeWithoutResult(status -> {
            Timestamp deadline = Timestamp.from(original);
            jdbc.update("""
                    UPDATE public.qa_generation SET stage = 'GENERATE', accepted_at = ?,
                        intake_deadline = ?, scheduled_deadline = ?, generation_deadline = ?, execution_deadline = ?
                    WHERE id = ?
                    """, Timestamp.from(original.minus(IDLE_WINDOW)), deadline, deadline, deadline, deadline, id);
            outbox.scheduleDeadlineInTx(id, original);
        });
        return original;
    }

    private static void append(StreamWriter stream, QaGenerationEntity generation, long batchNo, String text) {
        var credentials = new StreamBatchCredentials(generation.id(), generation.sessionId(),
                generation.answerVersionId(), generation.streamAttemptId(), generation.streamProducerExecutionEpoch(),
                batchNo, "deadline-batch-" + batchNo);
        var delta = new StreamEvents.Delta(generation.answerVersionId(), StreamEvents.Channel.CONTENT, text);
        assertThat(stream.delta(credentials, delta).committedBatchNo()).isEqualTo(batchNo);
    }

    private static void awaitSchedule(JdbcTemplate jdbc, UUID generationId, Instant replacement) {
        await().alias("a consumed deadline schedules its replacement").atMost(TIMEOUT)
                .until(() -> replacement.equals(timing(jdbc, generationId).scheduled()));
        assertThat(timing(jdbc, generationId).state()).isEqualTo("RUNNING");
    }

    private static void redeliverObsoleteDeadline(JdbcTemplate jdbc, GenerationWorkerChainFixture fixture,
            QaGenerationTopology topology, CachingConnectionFactory connection, UUID epoch, Instant original)
            throws InterruptedException {
        UUID id = fixture.generation().id();
        UUID taskId = GenerationOutbox.deadlineId(id, original.toEpochMilli());
        UUID messageId = jdbc.queryForObject("""
                SELECT message_id FROM public.async_outbox WHERE recovery_epoch = ? AND event_or_task_id = ?
                """, UUID.class, epoch, taskId);
        String payload = new GenerationPayloadCodec().encodeDeadline(
                new GenerationPayloads.Deadline(id, original.toEpochMilli()));
        var envelope = new MessageEnvelope(messageId, epoch, MessageKind.TASK, QaGenerationTopology.SCHEMA_VERSION,
                QaGenerationTopology.PRODUCER, QaGenerationTopology.QA_DEADLINE_TYPE, id, 1, taskId,
                QaGenerationTopology.TASK_EXCHANGE, topology.taskRoutingKey(QaGenerationTopology.QA_DEADLINE, id),
                1, payload, null, null);
        long previousLocks = fixture.lockCalls();
        assertThat(new RabbitPublisher(connection).publish(envelope.destination(), envelope.routingKey(), messageId,
                new MessageEnvelopeCodec().encode(envelope), Duration.ofSeconds(5)))
                .isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
        await().alias("the stale deadline is consumed").atMost(TIMEOUT).until(() -> fixture.lockCalls() > previousLocks);
        // Wait for the consumer's session lock to be released before reading its effects.
        jdbc.queryForObject("SELECT id FROM public.qa_session WHERE id = ? FOR SHARE", UUID.class, fixture.sessionId());
    }

    private static void assertTerminal(JdbcTemplate jdbc, GenerationWorkerChainFixture fixture,
            AnnotationConfigApplicationContext worker, Instant original, Instant first, Instant last) {
        UUID id = fixture.generation().id();
        assertThat(timing(jdbc, id).ended()).isAfterOrEqualTo(last);
        await().alias("the scheduler confirms every deadline").atMost(TIMEOUT).untilAsserted(() ->
                assertThat(jdbc.query("""
                        SELECT available_at FROM public.async_outbox
                        WHERE source_id = ? AND source_type = 'qa_deadline' AND publish_state = 'CONFIRMED'
                        ORDER BY available_at
                        """, (row, index) -> row.getTimestamp(1).toInstant(), id)).containsExactly(original, first, last));
        assertThat(jdbc.queryForList("""
                SELECT event_type FROM public.qa_stream_event WHERE session_id = ? ORDER BY seq
                """, String.class, fixture.sessionId())).containsExactly("delta", "delta", "failed");
        verify(fixture.mutations()).completeInTx(eq(id), eq(fixture.answerId()), eq("FAILED"),
                eq(GenerationTerminalFinalizer.TIMEOUT_CODE), any(Instant.class));
        verify(worker.getBean(QaGenerationRepository.class), never()).findOverdue(any(), any(), any());
    }

    private static Timing timing(JdbcTemplate jdbc, UUID id) {
        return jdbc.queryForObject("""
                SELECT scheduled_deadline, generation_deadline, state, ended_at
                FROM public.qa_generation WHERE id = ?
                """, (row, index) -> {
                    Timestamp ended = row.getTimestamp("ended_at");
                    return new Timing(row.getTimestamp("scheduled_deadline").toInstant(),
                            row.getTimestamp("generation_deadline").toInstant(), row.getString("state"),
                            ended == null ? null : ended.toInstant());
                }, id);
    }

    private record Timing(Instant scheduled, Instant deadline, String state, Instant ended) { }
}
