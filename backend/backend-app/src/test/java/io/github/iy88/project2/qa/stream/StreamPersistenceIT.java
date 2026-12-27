package io.github.iy88.project2.qa.stream;

import io.github.iy88.project2.contracts.course.EvidenceSearchPort.SectionRef;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;

import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.qa.InjectionSample;
import io.github.iy88.project2.qa.QaGenerationOptions;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import jakarta.persistence.EntityManager;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.flywaydb.core.Flyway;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.support.TransactionTemplate;

/** Real PostgreSQL coverage for raw stream output, sent basis, legal citations and pruning. */
class StreamPersistenceIT {
    private static final StreamPayloadCodec CODEC = new StreamPayloadCodec();

    private static PGSimpleDataSource source;
    private static SessionFactory sessionFactory;
    private static EntityManager entityManager;
    private static StreamRepository repository;
    private static JpaContentReader contentReader;
    private static JpaOutputMessageStore outputStore;
    private static TransactionTemplate transactions;

    @BeforeAll
    static void openIsolatedPostgres() {
        String url = System.getenv("I02_PG_TEST_URL");
        assumeTrue(url != null
                && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"));
        source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_PG_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        var config = new Configuration()
                .addAnnotatedClass(StreamEventEntity.class)
                .addAnnotatedClass(StreamBatchEntity.class)
                .addAnnotatedClass(CitationEntity.class)
                .addAnnotatedClass(AnswerBasisEntity.class);
        config.getProperties().put("hibernate.connection.datasource", source);
        sessionFactory = config.buildSessionFactory();
        entityManager = SharedEntityManagerCreator.createSharedEntityManager(sessionFactory);
        repository = new StreamRepository(entityManager);
        contentReader = new JpaContentReader(entityManager, new JpaAnswerBasisRepository(entityManager, CODEC),
                mock(MaterialSourcePorts.class));
        outputStore = new JpaOutputMessageStore(entityManager);
        transactions = new TransactionTemplate(new JpaTransactionManager(sessionFactory));
    }

    @AfterAll
    static void closeSessionFactory() {
        if (sessionFactory != null) {
            sessionFactory.close();
            sessionFactory = null;
        }
    }

    @Test
    void courseBasisSurvivesWithoutFileCitationsAndNeverExposesChunkKeysOverSse() {
        UUID answer = UUID.randomUUID();
        var ref = new SectionRef(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                "SECTION_BODY", 3L, "generation", "scope", "chunk-private");
        var payload = new StreamEvents.Sources(answer, false, List.of(), List.of(),
                List.of(), List.of(), List.of(ref));
        transactions.executeWithoutResult(status -> {
            fixtureSession(UUID.randomUUID(), UUID.randomUUID(), answer);
            repository.persistSources(payload);
        });
        assertThat(contentReader.sentCourseSources(List.of(answer))).containsExactly(ref);
        assertThat(contentReader.sentSources(answer)).isEmpty();
        assertThat(CODEC.write(payload)).contains("\"hasCourseEvidence\":true")
                .doesNotContain("chunk-private", "sections", ref.contentId().toString());
        assertThatThrownBy(() -> transactions.executeWithoutResult(status -> repository.persistSources(
                new StreamEvents.Sources(answer, false, List.of(), List.of(), List.of(), List.of()))))
                .isInstanceOf(StreamException.class);
        assertThat(contentReader.sentCourseSources(List.of(answer))).containsExactly(ref);
    }

    @Test
    void persistsBatchesWithGenerationAndActualAttemptReferences() {
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        UUID generation = UUID.randomUUID();
        UUID task = UUID.randomUUID();
        UUID item = UUID.randomUUID();
        UUID callId = UUID.randomUUID();
        UUID retryCallId = UUID.randomUUID();
        UUID streamAttempt = UUID.randomUUID();
        UUID nextStreamAttempt = UUID.randomUUID();
        Instant batchAt = Instant.parse("2026-12-19T00:00:00Z");
        transactions.executeWithoutResult(status -> {
            fixtureSession(session, question, answer);
            fixtureGeneration(session, question, answer, generation, streamAttempt, 1);
            fixtureAttempt(task, item, answer, callId, generation);
            fixtureAttempt(task, item, answer, retryCallId, generation);
            repository.addBatch(generation, streamAttempt, 1L, 1L, "hash-1", batchAt);
        });
        assertThat(streamAttempt).isNotEqualTo(callId).isNotEqualTo(retryCallId);
        Optional<String> firstHash = transactions.execute(status ->
                repository.findBatchHash(generation, streamAttempt, 1L));
        Optional<String> missingHash = transactions.execute(status ->
                repository.findBatchHash(generation, streamAttempt, 2L));
        assertThat(firstHash).contains("hash-1");
        assertThat(missingHash).isEmpty();
        var stored = transactions.execute(status -> entityManager.find(StreamBatchEntity.class,
                new StreamBatchEntity.Key(generation, streamAttempt, 1L)));
        assertThat(stored.producerExecutionEpoch()).isEqualTo(1L);
        assertThat(stored.payloadHash()).isEqualTo("hash-1");

        transactions.executeWithoutResult(status -> {
            entityManager.createNativeQuery("""
                    UPDATE public.qa_generation
                    SET stream_attempt_id = ?, stream_producer_execution_epoch = 2
                    WHERE id = ?
                    """).setParameter(1, nextStreamAttempt).setParameter(2, generation)
                    .executeUpdate();
            repository.addBatch(generation, nextStreamAttempt, 2L, 1L, "hash-other",
                    batchAt.plusSeconds(1));
        });
        Optional<String> otherHash = transactions.execute(status ->
                repository.findBatchHash(generation, nextStreamAttempt, 1L));
        assertThat(otherHash).contains("hash-other");
        var nextStored = transactions.execute(status -> entityManager.find(StreamBatchEntity.class,
                new StreamBatchEntity.Key(generation, nextStreamAttempt, 1L)));
        assertThat(nextStored.producerExecutionEpoch()).isEqualTo(2L);
        assertThat(nextStored.payloadHash()).isEqualTo("hash-other");
        assertThatThrownBy(() -> transactions.executeWithoutResult(status ->
                repository.addBatch(generation, callId, 2L, 2L, "hash-wrong", batchAt)))
                .isInstanceOf(RuntimeException.class)
                .hasStackTraceContaining("qa_stream_batch_stream_attempt_mismatch");
        Optional<String> wrongStreamHash = transactions.execute(status ->
                repository.findBatchHash(generation, callId, 2L));
        assertThat(wrongStreamHash).isEmpty();
        assertThatThrownBy(() -> transactions.executeWithoutResult(status ->
                repository.addBatch(generation, nextStreamAttempt, 2L, 1L, "hash-conflict",
                        batchAt))).isInstanceOf(RuntimeException.class);
        Optional<String> retainedHash = transactions.execute(status ->
                repository.findBatchHash(generation, nextStreamAttempt, 1L));
        assertThat(retainedHash).contains("hash-other");
    }

    @Test
    void storesRawOutputAndSeparatesSentBasisFromLegalCitedReferences() {
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        UUID citationOne = UUID.randomUUID();
        UUID citationThree = UUID.randomUUID();
        String content = "频谱分解见讲义。\r\n[ci";
        String contentRest = "te:3]\r\n\r\n```text\n[cite:1]\n```\n\n补充。\n\n" + InjectionSample.REPLY;
        transactions.executeWithoutResult(status -> {
            fixtureSession(session, question, answer);
            fixtureMaterial(material, version, file);
            outputStore.openOutputMessageInTx(answer);
            outputStore.appendChannelInTx(answer, StreamEvents.CHANNEL_THINKING, "先核对\r\n条件");
            outputStore.appendChannelInTx(answer, StreamEvents.CHANNEL_CONTENT, content);
            outputStore.appendChannelInTx(answer, StreamEvents.CHANNEL_CONTENT, contentRest);
            outputStore.sealOutputMessageInTx(answer, "COMPLETED");
            var viewOne = new QaViews.CitationView(citationOne, answer, material, version, file,
                    "资料", "a.pdf", "课程",
                    List.of(new QaViews.LocatorView("p=1", 0, 2)), "AVAILABLE", 1);
            var viewThree = new QaViews.CitationView(citationThree, answer, material, version, file,
                    "资料", "a.pdf", "课程",
                    List.of(new QaViews.LocatorView("p=3", 0, 2)), "AVAILABLE", 3);
            repository.persistSources(new StreamEvents.Sources(answer, true,
                    List.of(version), List.of(), List.of(viewOne, viewThree), List.of()));
        });

        var raw = transactions.execute(status -> contentReader.readAnswerContent(answer));
        assertThat(raw.thinking()).isEqualTo("先核对\r\n条件");
        assertThat(raw.content()).isEqualTo(content + contentRest);
        assertThat(raw.content()).doesNotContain("NOTICE");
        List<QaPorts.CitationRecord> sentSources = transactions.execute(status ->
                contentReader.sentSources(answer));
        List<QaPorts.CitationRecord> legalCitations = transactions.execute(status ->
                contentReader.citationsByAnswer(answer));
        Optional<QaPorts.CitationRecord> uncitedCitation = transactions.execute(status ->
                contentReader.citation(citationOne));
        Optional<QaPorts.CitationRecord> citedCitation = transactions.execute(status ->
                contentReader.citation(citationThree));
        assertThat(sentSources).extracting(QaPorts.CitationRecord::citationId)
                .containsExactly(citationOne, citationThree);
        assertThat(sentSources).extracting(QaPorts.CitationRecord::fileNameSnapshot)
                .containsExactly("a.pdf", "a.pdf");
        assertThat(legalCitations).extracting(QaPorts.CitationRecord::citationId)
                .containsExactly(citationThree);
        assertThat(uncitedCitation).isEmpty();
        assertThat(citedCitation).isPresent();
        assertThat(count("SELECT COUNT(*) FROM public.qa_llm_message WHERE answer_version_id = ?",
                answer)).isEqualTo(1L);
        assertThat(count("SELECT COUNT(*) FROM public.qa_llm_message WHERE answer_version_id = ? "
                + "AND message_status = 'COMPLETED' AND source = 'ASSISTANT_OUTPUT'", answer)).isEqualTo(1L);
        List<QaBasisEntry> basis = transactions.execute(status ->
                contentReader.readAnswerBasis(answer));
        assertThat(basis).containsExactly(new QaBasisEntry(material, version));
    }

    @Test
    void onlyUnfinishedOrFailedAnswersMayLackAnOutputMessage() {
        UUID answer = UUID.randomUUID();
        transactions.executeWithoutResult(status -> fixtureSession(UUID.randomUUID(), UUID.randomUUID(), answer));
        var pending = transactions.execute(status -> contentReader.readAnswerContent(answer));
        assertThat(pending.content()).isEmpty();
        transactions.executeWithoutResult(status -> entityManager.createNativeQuery("""
                UPDATE public.qa_answer_version SET state = 'COMPLETED', ended_at = clock_timestamp()
                WHERE id = ?
                """).setParameter(1, answer).executeUpdate());
        assertThatThrownBy(() -> transactions.execute(status -> contentReader.readAnswerContent(answer)))
                .isInstanceOf(io.github.iy88.project2.qa.QaFailure.class);
    }

    @Test
    void readsAuthoritativeRawOriginalTextChannelsExactlyFromLlmMessage() {
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        String content = "原始正文\r\n[cite:1]\r\n\r\n补充。";
        String thinking = "原始思考\n第二行";
        transactions.executeWithoutResult(status -> {
            fixtureSession(session, question, answer);
            entityManager.createNativeQuery("""
                    INSERT INTO public.qa_llm_message (message_id, role, message_status, content, thinking,
                      source, answer_version_id, sealed_at)
                    VALUES (?, 'ASSISTANT', 'COMPLETED', ?, ?, 'ASSISTANT_OUTPUT', ?, clock_timestamp())
                    """).setParameter(1, answer).setParameter(2, content).setParameter(3, thinking)
                    .setParameter(4, answer).executeUpdate();
        });
        var raw = transactions.execute(status -> contentReader.readAnswerContent(answer));
        assertThat(raw.answerVersionId()).isEqualTo(answer);
        assertThat(raw.thinking()).isEqualTo(thinking);
        assertThat(raw.content()).isEqualTo(content);
    }

    @Test
    void maintainsEventWatermarksAndPrunesOnlyBoundedExpiredPrefix() {
        UUID session = UUID.randomUUID();
        UUID question = UUID.randomUUID();
        UUID answer = UUID.randomUUID();
        Instant base = Instant.parse("2026-12-19T00:00:00Z");
        transactions.executeWithoutResult(status -> {
            fixtureSession(session, question, answer);
            repository.addEvent(session, 1L, StreamEvents.DELTA, answer,
                    "{\"answerVersionId\":\"" + answer + "\",\"channel\":\"CONTENT\","
                            + "\"textAppend\":\"one\"}", base);
            repository.addEvent(session, 2L, StreamEvents.COMPLETED, answer,
                    "{\"state\":\"COMPLETED\"}", base.plusSeconds(1));
            repository.addEvent(session, 3L, StreamEvents.DELTA, answer,
                    "{\"answerVersionId\":\"" + answer + "\",\"channel\":\"CONTENT\","
                            + "\"textAppend\":\"three\"}", base.plusSeconds(10));
            repository.addEvent(session, 4L, StreamEvents.FAILED, answer,
                    "{\"state\":\"FAILED\"}", base.plusSeconds(2));
            repository.addEvent(session, 5L, StreamEvents.COMPLETED, answer,
                    "{\"state\":\"COMPLETED\"}", base.plusSeconds(11));
        });
        var page = transactions.execute(status -> repository.readAfterEntities(session, 0L, 2));
        assertThat(page).extracting(StreamEventEntity::seq).containsExactly(1L, 2L);
        var otherPage = transactions.execute(status -> repository.readAfterEntities(session, 2L, 10));
        assertThat(otherPage).extracting(StreamEventEntity::seq).containsExactly(3L, 4L, 5L);
        var sessions = transactions.execute(status ->
                repository.expiredSessions(base.plusSeconds(10), 100));
        assertThat(sessions).contains(session);
        assertThat(prune(session, base.plusSeconds(10), 1)).isOne();
        assertThat(eventSeqs(session)).containsExactly(2L, 3L, 4L, 5L);
        assertThat(prune(session, base.plusSeconds(10), 5)).isOne();
        assertThat(eventSeqs(session)).containsExactly(3L, 4L, 5L);
        assertThat(prune(session, base.plusSeconds(10), 5)).isZero();
        assertThatThrownBy(() -> prune(session, base, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void publicationAndAdmissionSerializeBeforeAnyModelCall() throws Exception {
        try (var probe = new QaPublicationProbe(source)) {
            probe.checkAdmissionOrder();
        }
    }

    @Test
    void replacedContentAndLastUnbindingArchiveThroughRealHistoryReads() throws Exception {
        try (var probe = new QaPublicationProbe(source)) {
            probe.checkArchives();
        }
    }

    @Test
    void changingOnlyThePracticeKeyArchivesAnUnansweredSessionBeforeAdmission() throws Exception {
        try (var probe = new QaPublicationProbe(source)) {
            probe.checkPracticeReplacement();
        }
    }

    static void seedCompleted(UUID session, UUID answer, UUID actor, UUID course, UUID material, SectionRef ref) {
        transactions.executeWithoutResult(status -> {
            fixtureSession(session, UUID.randomUUID(), answer);
            outputStore.openOutputMessageInTx(answer);
            outputStore.appendChannelInTx(answer, StreamEvents.CHANNEL_CONTENT, "original answer");
            outputStore.sealOutputMessageInTx(answer, "COMPLETED");
            if (material == null) {
                repository.persistSources(new StreamEvents.Sources(answer, false, List.of(), List.of(),
                        List.of(), List.of(), List.of(ref)));
            } else {
                UUID version = UUID.randomUUID();
                UUID file = UUID.randomUUID();
                fixtureMaterial(material, version, file);
                var view = new QaViews.CitationView(UUID.randomUUID(), answer, material, version, file,
                        "Notes", "a.pdf", "A", List.of(), "AVAILABLE", 1);
                repository.persistSources(new StreamEvents.Sources(answer, true, List.of(version),
                        List.of(), List.of(view), List.of()));
            }
            entityManager.createNativeQuery("UPDATE qa_answer_version SET state = 'COMPLETED', ended_at = now() WHERE id = ?")
                    .setParameter(1, answer).executeUpdate();
            entityManager.createNativeQuery("""
                    UPDATE qa_session SET owner_id = ?, active_answer_id = ?, origin_type = 'COURSE', course_id = ?,
                        origin_snapshot = jsonb_build_object('type', 'COURSE', 'courseId', CAST(? AS text),
                          'titleSnapshots', jsonb_build_object('courseTitle', 'A')) WHERE id = ?
                    """).setParameter(1, actor).setParameter(2, answer).setParameter(3, course)
                    .setParameter(4, course).setParameter(5, session).executeUpdate();
        });
    }

    private static void fixtureSession(UUID session, UUID question, UUID answer) {
        entityManager.createNativeQuery("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', jsonb_build_object('type','DIRECT','titleSnapshots','{}'::jsonb))
                """).setParameter(1, session).setParameter(2, UUID.randomUUID()).executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO public.qa_question_version (id, session_id, question_id, version_no,
                  prompt_markdown)
                VALUES (?, ?, ?, 1, 'question')
                """).setParameter(1, question).setParameter(2, session)
                .setParameter(3, question).executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO public.qa_answer_version (id, session_id, question_version_id,
                  version_no, state)
                VALUES (?, ?, ?, 1, 'QUEUED')
                """).setParameter(1, answer).setParameter(2, session)
                .setParameter(3, question).executeUpdate();
    }

    private static void fixtureMaterial(UUID material, UUID version, UUID file) {
        entityManager.createNativeQuery("""
                INSERT INTO public.material (id, name, current_maintainer_id, created_by)
                VALUES (?, 'Material', ?, ?)
                """).setParameter(1, material).setParameter(2, UUID.randomUUID())
                .setParameter(3, UUID.randomUUID()).executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO public.material_version (id, material_id, version_no, version_status,
                  created_by)
                VALUES (?, ?, 1, 'EDITING', ?)
                """).setParameter(1, version).setParameter(2, material)
                .setParameter(3, UUID.randomUUID()).executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO public.material_file (id, version_id, upload_id, file_name, media_type,
                  size_bytes, upload_status, extraction_status)
                VALUES (?, ?, ?, 'a.pdf', 'application/pdf', 1, 'CONFIRMED', 'READY')
                """).setParameter(1, file).setParameter(2, version)
                .setParameter(3, UUID.randomUUID()).executeUpdate();
    }

    private static void fixtureGeneration(UUID session, UUID question, UUID answer,
            UUID generation, UUID streamAttempt, int producerExecutionEpoch) {
        Instant now = Instant.parse("2026-12-19T00:00:00Z");
        var options = QaGenerationOptions.resolve(QaGenerationOptions.Request.defaults(),
                QaGenerationOptions.Policy.dashScopeVerified());
        entityManager.createNativeQuery("""
                INSERT INTO public.qa_generation (id, session_id, question_version_id,
                  answer_version_id, actor_id, access_level, request_id, payload_hash, state,
                  stage, generation_deadline, accepted_at, stream_attempt_id,
                  stream_producer_execution_epoch,
                     requested_query_rewrite_enabled, effective_query_rewrite_enabled,
                     effective_thinking_level, options_version, options_fingerprint)
                VALUES (?, ?, ?, ?, ?, 'STUDENT', ?, 'hash', 'RUNNING', 'GENERATE', ?, ?, ?, ?,
                     false, false, 'MEDIUM', ?, ?)
                """).setParameter(1, generation).setParameter(2, session)
                .setParameter(3, question).setParameter(4, answer)
                .setParameter(5, UUID.randomUUID()).setParameter(6, UUID.randomUUID())
                .setParameter(7, now.plusSeconds(60)).setParameter(8, now)
                .setParameter(9, streamAttempt).setParameter(10, producerExecutionEpoch)
                .setParameter(11, options.version()).setParameter(12, options.fingerprint())
                .executeUpdate();
    }

    private static void fixtureAttempt(UUID task, UUID item, UUID answer, UUID attempt,
            UUID generation) {
        Instant now = Instant.parse("2026-12-19T00:00:00Z");
        entityManager.createNativeQuery("""
                INSERT INTO public.model_task (id, caller, request_id, business_ref, operation,
                  provider, model, deadline, payload_hash)
                VALUES (?, 'qa-generation', ?, ?, 'GENERATION', 'dashscope', 'qwen', ?, 'hash')
                ON CONFLICT (id) DO NOTHING
                """).setParameter(1, task).setParameter(2, UUID.randomUUID())
                .setParameter(3, generation.toString()).setParameter(4, now.plusSeconds(60))
                .executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO public.model_task_item (id, task_id, ordinal, input_ref)
                VALUES (?, ?, 0, 'input')
                ON CONFLICT (id) DO NOTHING
                """).setParameter(1, item).setParameter(2, task).executeUpdate();
        entityManager.createNativeQuery("""
                INSERT INTO public.model_attempt (call_id, provider, model, operation, purpose,
                  started_at, outcome, task_id, item_id, answer_version_id)
                VALUES (?, 'dashscope', 'qwen', 'GENERATION', 'QA_GENERATION', ?, 'PREPARED', ?,
                  ?, ?)
                """).setParameter(1, attempt).setParameter(2, now)
                .setParameter(3, task).setParameter(4, item).setParameter(5, answer)
                .executeUpdate();
    }

    private static long count(String sql, UUID id) {
        return ((Number) entityManager.createNativeQuery(sql).setParameter(1, id)
                .getSingleResult()).longValue();
    }

    private static int prune(UUID session, Instant cutoff, int maxRows) {
        Integer removed = transactions.execute(status ->
                repository.pruneExpiredPrefix(session, cutoff, maxRows));
        return removed == null ? 0 : removed;
    }

    private static List<Long> eventSeqs(UUID session) {
        List<StreamEventEntity> events = transactions.execute(status ->
                repository.readAfterEntities(session, 0L, 100));
        return events == null ? List.of() : events.stream().map(StreamEventEntity::seq).toList();
    }
}
