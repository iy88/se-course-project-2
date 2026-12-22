package io.github.iy88.project2.qa.stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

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

/** Real PostgreSQL coverage for stream events, batches, answer parts, and content reads. */
class StreamPersistenceIT {
    private static final StreamPayloadCodec CODEC = new StreamPayloadCodec();

    private static SessionFactory sessionFactory;
    private static EntityManager entityManager;
    private static StreamRepository repository;
    private static JpaContentReader contentReader;
    private static TransactionTemplate transactions;

    @BeforeAll
    static void openIsolatedPostgres() {
        String url = System.getenv("I02_PG_TEST_URL");
        assumeTrue(url != null
                && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/issue81_scope_it"));
        var source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(System.getenv("I02_PG_TEST_USERNAME"));
        source.setPassword(System.getenv("I02_PG_TEST_PASSWORD"));
        Flyway.configure().dataSource(source).load().migrate();
        var config = new Configuration()
                .addAnnotatedClass(StreamEventEntity.class)
                .addAnnotatedClass(StreamBatchEntity.class)
                .addAnnotatedClass(AnswerPartEntity.class)
                .addAnnotatedClass(CitationEntity.class)
                .addAnnotatedClass(PartCitationEntity.class)
                .addAnnotatedClass(AnswerBasisEntity.class);
        config.getProperties().put("hibernate.connection.datasource", source);
        sessionFactory = config.buildSessionFactory();
        entityManager = SharedEntityManagerCreator.createSharedEntityManager(sessionFactory);
        repository = new StreamRepository(entityManager);
        contentReader = new JpaContentReader(entityManager, CODEC);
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
    void persistsAndReadsBatchesPartsCitationsWithDeduplication() {
        UUID generation = UUID.randomUUID();
        UUID attempt = UUID.randomUUID();
        UUID otherAttempt = UUID.randomUUID();
        Instant batchAt = Instant.parse("2026-12-19T00:00:00Z");

        transactions.executeWithoutResult(status -> {
            repository.addBatch(generation, attempt, 4L, 1L, "hash-1", batchAt);
            repository.addBatch(generation, otherAttempt, 5L, 1L, "hash-other",
                    batchAt.plusSeconds(1));
        });
        var firstHash = transactions.execute(status ->
                repository.findBatchHash(generation, attempt, 1L));
        assertThat(firstHash).contains("hash-1");
        var otherHash = transactions.execute(status ->
                repository.findBatchHash(generation, otherAttempt, 1L));
        assertThat(otherHash).contains("hash-other");
        var missingBatch = transactions.execute(status ->
                repository.findBatchHash(generation, attempt, 2L));
        assertThat(missingBatch).isEmpty();
        var missingGeneration = transactions.execute(status ->
                repository.findBatchHash(UUID.randomUUID(), attempt, 1L));
        assertThat(missingGeneration).isEmpty();
        transactions.executeWithoutResult(status -> {
            var stored = entityManager.find(StreamBatchEntity.class,
                    new StreamBatchEntity.Key(generation, attempt, 1L));
            assertThat(stored).isNotNull();
            assertThat(stored.generationId()).isEqualTo(generation);
            assertThat(stored.attemptId()).isEqualTo(attempt);
            assertThat(stored.producerExecutionEpoch()).isEqualTo(4L);
            assertThat(stored.batchNo()).isEqualTo(1L);
            assertThat(stored.payloadHash()).isEqualTo("hash-1");
            assertThat(stored.committedAt()).isEqualTo(batchAt);
        });
        assertThatThrownBy(() -> transactions.executeWithoutResult(status ->
                repository.addBatch(generation, attempt, 9L, 1L, "hash-conflict", batchAt)))
                .isInstanceOf(RuntimeException.class);
        var originalHash = transactions.execute(status ->
                repository.findBatchHash(generation, attempt, 1L));
        assertThat(originalHash).contains("hash-1");

    }

    @Test
    void readsPartsAndCitationsAcrossTransactions() {
        UUID answer = UUID.randomUUID();
        UUID otherAnswer = UUID.randomUUID();
        UUID partOne = UUID.randomUUID();
        UUID partTwo = UUID.randomUUID();
        UUID otherPart = UUID.randomUUID();
        UUID citationOne = UUID.randomUUID();
        UUID citationTwo = UUID.randomUUID();
        UUID citationThree = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID materialOne = UUID.randomUUID();
        UUID materialTwo = UUID.randomUUID();
        UUID fileOne = UUID.randomUUID();
        UUID fileTwo = UUID.randomUUID();
        var viewOne = new QaViews.CitationView(citationOne, answer, material, materialOne,
                fileOne, "资料 A", "a.pdf", "课程", List.of(
                        new QaViews.LocatorView("p=1", 0, 4),
                        new QaViews.LocatorView("p=2", null, null)), "AVAILABLE", 1);
        var viewTwo = new QaViews.CitationView(citationTwo, answer, material, materialTwo,
                fileTwo, "资料 B", "b.pdf", null, List.of(), "AVAILABLE", 3);
        var viewThree = new QaViews.CitationView(citationThree, answer, material, materialOne,
                fileOne, "资料 A2", "a2.pdf", "课程",
                List.of(new QaViews.LocatorView("p=3", null, 9)), "AVAILABLE", 5);
        transactions.executeWithoutResult(status -> {
            repository.persistSources(new StreamEvents.Sources(answer, false, List.of(),
                    List.of(), List.of(viewOne, viewTwo)));
            repository.persistSources(new StreamEvents.Sources(answer, true, List.of(),
                    List.of(), List.of(viewThree)));
            repository.persistCitations(answer, List.of(viewOne, viewTwo, viewThree));
            repository.persistCitations(answer, List.of(viewOne));
            repository.appendPartDelta(answer, partOne, "GENERAL", "First ");
            repository.appendPartDelta(answer, partOne, "GENERAL", "second");
            repository.appendPartDelta(answer, partTwo, "MATERIAL", "Evidence");
            repository.appendPartDelta(otherAnswer, otherPart, "NOTICE", "Other");
            var deltaOne = new StreamEvents.Delta(answer, partOne, "GENERAL", "",
                    List.of(citationTwo, citationOne));
            repository.linkCitations(deltaOne);
            repository.linkCitations(deltaOne);
            var deltaTwo = new StreamEvents.Delta(answer, partTwo, "MATERIAL", "",
                    List.of(citationTwo));
            repository.linkCitations(deltaTwo);
            repository.linkCitations(deltaTwo);
        });
        assertThatThrownBy(() -> transactions.executeWithoutResult(status ->
                repository.appendPartDelta(answer, partOne, "MATERIAL", "bad")))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(
                        failure.code()).isEqualTo(StreamException.Code.INVALID_REQUEST));
        assertThatThrownBy(() -> transactions.executeWithoutResult(status ->
                repository.appendPartDelta(otherAnswer, partOne, "GENERAL", "bad")))
                .isInstanceOfSatisfying(StreamException.class, failure -> assertThat(
                        failure.code()).isEqualTo(StreamException.Code.INVALID_REQUEST));

        transactions.executeWithoutResult(status -> {
            AnswerPartEntity storedOne = entityManager.find(AnswerPartEntity.class, partOne);
            assertThat(storedOne).isNotNull();
            assertThat(storedOne.id()).isEqualTo(partOne);
            assertThat(storedOne.answerVersionId()).isEqualTo(answer);
            assertThat(storedOne.ordinal()).isZero();
            assertThat(storedOne.kind()).isEqualTo("GENERAL");
            assertThat(storedOne.markdown()).isEqualTo("First second");
            AnswerPartEntity storedTwo = entityManager.find(AnswerPartEntity.class, partTwo);
            assertThat(storedTwo).isNotNull();
            assertThat(storedTwo.ordinal()).isOne();
            assertThat(storedTwo.kind()).isEqualTo("MATERIAL");
            assertThat(storedTwo.markdown()).isEqualTo("Evidence");
            assertThat(count("SELECT COUNT(*) FROM public.qa_answer_part"
                    + " WHERE answer_version_id = ?", answer)).isEqualTo(2L);
            assertThat(count("SELECT COUNT(*) FROM public.qa_answer_basis"
                    + " WHERE answer_version_id = ?", answer)).isEqualTo(2L);
            assertThat(count("SELECT COUNT(*) FROM public.qa_part_citation pc"
                    + " JOIN public.qa_answer_part p ON p.id = pc.part_id"
                    + " WHERE p.answer_version_id = ?", answer)).isEqualTo(3L);
        });
        transactions.executeWithoutResult(status -> repository.persistSources(
                new StreamEvents.Sources(answer, false, List.of(), List.of(), List.of(viewOne))));
        assertThat(count("SELECT COUNT(*) FROM public.qa_answer_basis"
                + " WHERE answer_version_id = ?", answer)).isEqualTo(2L);

        var expectedOne = new QaPorts.CitationRecord(citationOne, answer, material, materialOne,
                fileOne, "资料 A", "a.pdf", "课程", List.of(
                        new QaPorts.Locator("p=1", 0, 4),
                        new QaPorts.Locator("p=2", null, null)), null, 1);
        var expectedTwo = new QaPorts.CitationRecord(citationTwo, answer, material, materialTwo,
                fileTwo, "资料 B", "b.pdf", null, List.of(), null, 3);
        var expectedThree = new QaPorts.CitationRecord(citationThree, answer, material,
                materialOne, fileOne, "资料 A2", "a2.pdf", "课程",
                List.of(), null, 5);
        verifyContent(answer, otherAnswer, partOne, partTwo, otherPart, citationOne, citationTwo,
                expectedOne, expectedTwo, expectedThree);
        UUID sourcesOnly = UUID.randomUUID();
        var uncitedSource = new QaViews.CitationView(UUID.randomUUID(), sourcesOnly, material,
                materialOne, fileOne, "资料 A", "a.pdf", "课程", List.of(), "AVAILABLE", 1);
        transactions.executeWithoutResult(status -> repository.persistSources(
                new StreamEvents.Sources(sourcesOnly, false, List.of(), List.of(), List.of(uncitedSource))));
        assertThat(count("SELECT COUNT(*) FROM public.qa_answer_basis"
                + " WHERE answer_version_id = ?", sourcesOnly)).isEqualTo(1L);
        assertThat(count("SELECT COUNT(*) FROM public.qa_citation"
                + " WHERE answer_version_id = ?", sourcesOnly)).isZero();
    }

    private void verifyContent(UUID answer, UUID otherAnswer, UUID partOne, UUID partTwo, UUID otherPart,
            UUID citationOne, UUID citationTwo, QaPorts.CitationRecord expectedOne,
            QaPorts.CitationRecord expectedTwo, QaPorts.CitationRecord expectedThree) {
        var parts = transactions.execute(status -> contentReader.parts(answer));
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0).partId()).isEqualTo(partOne);
        assertThat(parts.get(0).kind()).isEqualTo(QaPorts.PartKind.GENERAL);
        assertThat(parts.get(0).markdown()).isEqualTo("First second");
        assertThat(parts.get(0).citationIds()).containsExactly(citationTwo, citationOne);
        assertThat(parts.get(1).partId()).isEqualTo(partTwo);
        assertThat(parts.get(1).kind()).isEqualTo(QaPorts.PartKind.MATERIAL);
        assertThat(parts.get(1).markdown()).isEqualTo("Evidence");
        assertThat(parts.get(1).citationIds()).containsExactly(citationTwo);
        var otherParts = transactions.execute(status -> contentReader.parts(otherAnswer));
        assertThat(otherParts).hasSize(1);
        assertThat(otherParts.getFirst().partId()).isEqualTo(otherPart);
        assertThat(otherParts.getFirst().kind()).isEqualTo(QaPorts.PartKind.NOTICE);
        var unknownParts = transactions.execute(status ->
                contentReader.parts(UUID.randomUUID()));
        assertThat(unknownParts).isEmpty();
        assertThat(contentReader.parts(null)).isEmpty();

        var citations = transactions.execute(status ->
                contentReader.citationsByAnswer(answer));
        assertThat(citations).containsExactly(expectedOne, expectedTwo, expectedThree);
        var firstCitation = transactions.execute(status ->
                contentReader.citation(citationOne));
        assertThat(firstCitation).contains(expectedOne);
        var unknownCitation = transactions.execute(status ->
                contentReader.citation(UUID.randomUUID()));
        assertThat(unknownCitation).isEmpty();
        var selectedCitations = transactions.execute(status ->
                contentReader.citationsByIds(List.of(citationTwo, citationOne)));
        assertThat(selectedCitations)
                .containsExactly(expectedOne, expectedTwo);
        var emptyCitations = transactions.execute(status ->
                contentReader.citationsByIds(List.of()));
        assertThat(emptyCitations).isEmpty();
        var unknownAnswer = transactions.execute(status ->
                contentReader.citationsByAnswer(UUID.randomUUID()));
        assertThat(unknownAnswer).isEmpty();
        assertThat(contentReader.citationsByAnswer(null)).isEmpty();
        assertThat(contentReader.citation(null)).isEmpty();
        assertThat(contentReader.citationsByIds(null)).isEmpty();
    }

    @Test
    void readsLegacyNullOrdinalsAndLegacyLocatorShapes() {
        UUID answer = UUID.randomUUID();
        UUID part = UUID.randomUUID();
        UUID citation = UUID.randomUUID();
        UUID material = UUID.randomUUID();
        UUID materialVersion = UUID.randomUUID();
        UUID materialFile = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            entityManager.createNativeQuery("""
                    INSERT INTO public.qa_answer_part (id, answer_version_id, ordinal, kind, markdown)
                    VALUES (?, ?, 0, 'GENERAL', 'legacy')
                    """).setParameter(1, part).setParameter(2, answer).executeUpdate();
            entityManager.createNativeQuery("""
                    INSERT INTO public.qa_citation (citation_id, answer_version_id, material_id,
                      material_version_id, material_file_id, title_snapshot, file_name_snapshot,
                      course_title_snapshot, locator_snapshot)
                    VALUES (?, ?, ?, ?, ?, 'Legacy', 'legacy.pdf', NULL, CAST(? AS jsonb))
                    """).setParameter(1, citation).setParameter(2, answer).setParameter(3, material)
                    .setParameter(4, materialVersion).setParameter(5, materialFile)
                    .setParameter(6, "{\"unitRef\":\"p=9\"}").executeUpdate();
            entityManager.createNativeQuery("""
                    INSERT INTO public.qa_part_citation (part_id, citation_id, ordinal)
                    VALUES (?, ?, NULL)
                    """).setParameter(1, part).setParameter(2, citation).executeUpdate();
            entityManager.createNativeQuery("""
                    INSERT INTO public.qa_answer_basis (answer_version_id, material_version_id,
                      material_id)
                    VALUES (?, ?, NULL)
                    """).setParameter(1, answer).setParameter(2, materialVersion).executeUpdate();
        });

        List<QaPorts.AnswerPart> legacyParts = transactions.execute(
                status -> contentReader.parts(answer));
        assertThat(legacyParts).singleElement().satisfies(projected ->
                assertThat(projected.citationIds()).containsExactly(citation));
        Optional<QaPorts.CitationRecord> legacyCitation = transactions.execute(
                status -> contentReader.citation(citation));
        assertThat(legacyCitation).get().satisfies(projected ->
                assertThat(projected.locators())
                        .containsExactly(new QaPorts.Locator("p=9", null, null)));
        List<QaBasisEntry> legacyBasis = transactions.execute(
                status -> contentReader.readAnswerBasis(answer));
        assertThat(legacyBasis).containsExactly(new QaBasisEntry(material, materialVersion));
    }

    @Test
    void maintainsEventWatermarksAndPrunesOnlyBoundedExpiredPrefix() {
        UUID session = UUID.randomUUID();
        UUID otherSession = UUID.randomUUID();
        UUID answerA = UUID.randomUUID();
        UUID answerB = UUID.randomUUID();
        Instant base = Instant.parse("2026-12-19T00:00:00Z");
        transactions.executeWithoutResult(status -> {
            repository.addEvent(session, 1L, StreamEvents.DELTA, answerA,
                    "{\"markdownAppend\":\"one\"}", base);
            repository.addEvent(session, 2L, StreamEvents.COMPLETED, answerA,
                    "{\"state\":\"COMPLETED\"}", base.plusSeconds(1));
            repository.addEvent(session, 3L, StreamEvents.DELTA, answerB,
                    "{\"markdownAppend\":\"three\"}", base.plusSeconds(10));
            repository.addEvent(session, 4L, StreamEvents.FAILED, answerA,
                    "{\"state\":\"FAILED\"}", base.plusSeconds(2));
            repository.addEvent(session, 5L, StreamEvents.COMPLETED, answerB,
                    "{\"state\":\"COMPLETED\"}", base.plusSeconds(11));
            repository.addEvent(otherSession, 1L, StreamEvents.DELTA, answerB,
                    "{\"markdownAppend\":\"other\"}", base);
        });
        var page = transactions.execute(status ->
                repository.readAfterEntities(session, 0L, 2));
        assertThat(page).extracting(StreamEventEntity::seq).containsExactly(1L, 2L);
        assertThat(page.getFirst().sessionId()).isEqualTo(session);
        assertThat(page.getFirst().eventType()).isEqualTo(StreamEvents.DELTA);
        assertThat(page.getFirst().answerVersionId()).isEqualTo(answerA);
        assertThat(page.getFirst().createdAt()).isEqualTo(base);
        assertThat(CODEC.readTree(page.getFirst().payload()).path("markdownAppend").asText())
                .isEqualTo("one");
        var remainingEvents = transactions.execute(status ->
                repository.readAfterEntities(session, 2L, 10));
        assertThat(remainingEvents)
                .extracting(StreamEventEntity::seq).containsExactly(3L, 4L, 5L);
        var afterLast = transactions.execute(status ->
                repository.readAfterEntities(session, 5L, 10));
        assertThat(afterLast).isEmpty();
        var otherEvents = transactions.execute(status ->
                repository.readAfterEntities(otherSession, 0L, 10));
        assertThat(otherEvents)
                .extracting(StreamEventEntity::seq).containsExactly(1L);
        assertTerminal(session, answerA, 4L, StreamEvents.FAILED);
        assertTerminal(session, answerB, 5L, StreamEvents.COMPLETED);
        var unknownTerminal = transactions.execute(status ->
                repository.findTerminalEntity(session, UUID.randomUUID()));
        assertThat(unknownTerminal).isEmpty();
        var missingTerminal = transactions.execute(status ->
                repository.findTerminalEntity(otherSession, answerB));
        assertThat(missingTerminal).isEmpty();

        assertThatThrownBy(() -> repository.pruneExpiredPrefix(session, base, 0))
                .isInstanceOf(IllegalArgumentException.class);
        Instant cutoff = base.plusSeconds(10);
        assertThat(prune(session, cutoff, 1)).isOne();
        assertThat(eventSeqs(session)).containsExactly(2L, 3L, 4L, 5L);
        assertThat(prune(session, cutoff, 5)).isOne();
        assertThat(eventSeqs(session)).containsExactly(3L, 4L, 5L);
        assertThat(prune(session, cutoff, 5)).isZero();
        transactions.executeWithoutResult(status -> repository.addEvent(session, 6L,
                StreamEvents.DELTA, answerB, "{\"markdownAppend\":\"six\"}",
                base.plusSeconds(12)));
        assertThat(eventSeqs(session)).containsExactly(3L, 4L, 5L, 6L);

        UUID pruneOnly = UUID.randomUUID();
        transactions.executeWithoutResult(status -> {
            for (long seq = 1; seq <= 5; seq++) {
                repository.addEvent(pruneOnly, seq, StreamEvents.DELTA, answerA,
                        "{\"seq\":" + seq + "}", base);
            }
        });
        Instant later = base.plusSeconds(60);
        assertThat(prune(pruneOnly, later, 2)).isEqualTo(2);
        assertThat(prune(pruneOnly, later, 2)).isEqualTo(2);
        assertThat(prune(pruneOnly, later, 2)).isOne();
        assertThat(prune(pruneOnly, later, 2)).isZero();
        assertThat(eventSeqs(pruneOnly)).isEmpty();
        assertThat(eventSeqs(otherSession)).containsExactly(1L);
    }

    private static long count(String sql, UUID id) {
        return ((Number) entityManager.createNativeQuery(sql).setParameter(1, id)
                .getSingleResult()).longValue();
    }

    private static void assertTerminal(UUID session, UUID answer, long seq, String type) {
        var terminal = transactions.execute(status ->
                repository.findTerminalEntity(session, answer));
        assertThat(terminal).isPresent();
        assertThat(terminal.orElseThrow().seq()).isEqualTo(seq);
        assertThat(terminal.orElseThrow().eventType()).isEqualTo(type);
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
