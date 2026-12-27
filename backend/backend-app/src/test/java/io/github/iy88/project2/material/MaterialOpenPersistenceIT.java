package io.github.iy88.project2.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.LearningPorts;
import io.github.iy88.project2.contracts.course.MaterialPorts;
import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.material.access.MaterialAccess;
import io.github.iy88.project2.material.access.MaterialOpenFactRepository;
import io.github.iy88.project2.material.access.MaterialOpenFeedHeadRepository;
import io.github.iy88.project2.material.access.MaterialOpenProjectionOutbox;
import io.github.iy88.project2.material.access.MaterialPortsImpl;
import io.github.iy88.project2.material.access.MaterialRecordTitlesAdapter;
import io.github.iy88.project2.material.access.MaterialSourcePortsAdapter;
import io.github.iy88.project2.material.audit.MaterialChangeLogRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.review.MaterialJointReviews;
import io.github.iy88.project2.material.review.MaterialReviewRepository;
import io.github.iy88.project2.material.review.MaterialReviews;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.upload.MaterialUploads;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.material.version.MaterialVersions;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import jakarta.persistence.EntityManagerFactory;
import org.flywaydb.core.Flyway;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.ArgumentCaptor;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Real PostgreSQL transactions for stable reference opens, version upgrades and withdraw races. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class MaterialOpenPersistenceIT {
    private static final Instant NOW = Instant.parse("2026-12-11T04:25:00Z");
    private static final UUID EPOCH = UUID.fromString("00000000-0000-4000-8000-000000000010");
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID MATERIAL = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID VERSION = UUID.fromString("00000000-0000-4000-8000-000000000003");
    private static final UUID FILE = UUID.fromString("00000000-0000-4000-8000-000000000004");
    private static final UUID COURSE = UUID.fromString("00000000-0000-4000-8000-000000000006");
    private static final UUID CONTENT = UUID.fromString("00000000-0000-4000-8000-000000000007");
    private static final UUID SECTION = UUID.fromString("00000000-0000-4000-8000-000000000008");
    private static final UUID REFERENCE = UUID.fromString("00000000-0000-4000-8000-000000000009");

    private static String database;
    private static PGSimpleDataSource adminSource;
    private static PGSimpleDataSource appSource;
    private static JdbcTemplate jdbc;
    private static AnnotationConfigApplicationContext context;
    private static MaterialAccess access;
    private static TransactionTemplate transactions;
    private static CoursePorts ports;
    private static MaterialReviews reviews;
    private static MaterialTasks tasks;
    private static PublicationPort publicationPort;

    @BeforeAll
    static void createIsolatedDatabase() throws IOException {
        database = "material_it_" + UUID.randomUUID().toString().replace("-", "");
        Properties settings = properties("it.dbInitEnvFile");
        String adminUrl = settings.getProperty("DATABASE_URL");
        if (!adminUrl.endsWith("/postgres")) {
            throw new IllegalArgumentException("Integration admin URL must target the postgres database");
        }
        adminSource = source(adminUrl, settings.getProperty("DATABASE_USERNAME"),
                settings.getProperty("DATABASE_PASSWORD"));
        new JdbcTemplate(adminSource).execute("CREATE DATABASE " + database);
        appSource = source(adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database,
                settings.getProperty("DATABASE_USERNAME"), settings.getProperty("DATABASE_PASSWORD"));
        Flyway.configure().dataSource(appSource).defaultSchema("public").load().migrate();
        jdbc = new JdbcTemplate(appSource);
        context = materialContext(appSource);
        access = context.getBean(MaterialAccess.class);
        reviews = context.getBean(MaterialReviews.class);
        tasks = context.getBean(MaterialTasks.class);
        publicationPort = context.getBean(PublicationPort.class);
        transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
    }

    @BeforeEach
    void resetData() {
        jdbc.execute("""
                TRUNCATE public.material_open_fact, public.material_open_feed_head,
                    public.material_extraction_block, public.material_extraction,
                    public.material_feedback_revision, public.material_review, public.material_create_request,
                    public.material_change_log, public.material_takedown_request, public.material_upload_ticket,
                    public.material_file, public.material_version, public.material_object, public.material,
                    public.async_outbox CASCADE
                """);
        jdbc.update("DELETE FROM public.async_runtime_state");
        jdbc.update("""
                INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'material-open-it')
                """, EPOCH);
        jdbc.update("INSERT INTO public.material_open_feed_head (id, last_seq) VALUES (1, 0)");
        seedMaterial(MATERIAL, VERSION, FILE);
        var uploads = context.getBean(MaterialUploads.class);
        org.mockito.Mockito.reset(uploads, tasks, publicationPort);
        when(uploads.objectKey(any())).thenReturn("object-key");
        when(uploads.signObject(anyString(), any())).thenReturn("https://signed.example/object");
        ports = context.getBean(CoursePorts.class);
        org.mockito.Mockito.reset(ports);
        CoursePorts.SectionReference reference = new CoursePorts.SectionReference(
                new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL),
                MATERIAL, CoursePorts.DisplayMode.PDF);
        when(ports.resolveReference(any(), any(), any())).thenReturn(reference);
        when(ports.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(),
                List.of(reference.binding()), List.of(), List.of()));
    }

    @AfterAll
    static void dropIsolatedDatabase() {
        if (context != null) {
            context.close();
            context = null;
        }
        if (adminSource != null) {
            new JdbcTemplate(adminSource).execute("DROP DATABASE IF EXISTS " + database + " WITH (FORCE)");
            adminSource = null;
        }
        jdbc = null;
    }

    @Test
    void aStableCourseReferenceOpensTheCurrentAvailableVersion() {
        UUID nextVersion = UUID.randomUUID();
        UUID nextFile = UUID.randomUUID();
        replaceAvailableWith(nextVersion, nextFile, "v2.pdf");

        String url = access.openReference(ACTOR, AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, null,
                null, NOW);

        assertEquals("https://signed.example/object", url);
        assertEquals(1, count("SELECT count(*) FROM public.material_open_fact"));
        Map<String, Object> fact = jdbc.queryForMap(
                "SELECT material_id, material_version_id, file_id, source, feed_seq FROM public.material_open_fact");
        assertEquals(MATERIAL, fact.get("material_id"));
        assertEquals(nextVersion, fact.get("material_version_id"));
        assertEquals(nextFile, fact.get("file_id"));
        assertEquals("REFERENCE", fact.get("source"));
        assertEquals(1L, ((Number) fact.get("feed_seq")).longValue());
    }

    @Test
    void aPinnedReferenceOpensTheDisplayedAvailableVersion() {
        UUID nextVersion = UUID.randomUUID();
        UUID nextFile = UUID.randomUUID();
        replaceAvailableWith(nextVersion, nextFile, "v2.pdf");

        String url = access.openReference(ACTOR, AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE,
                nextVersion, null, NOW);

        assertEquals("https://signed.example/object", url);
        Map<String, Object> fact = jdbc.queryForMap(
                "SELECT material_id, material_version_id, file_id, source FROM public.material_open_fact");
        assertEquals(MATERIAL, fact.get("material_id"));
        assertEquals(nextVersion, fact.get("material_version_id"));
        assertEquals(nextFile, fact.get("file_id"));
        assertEquals("REFERENCE", fact.get("source"));
    }

    @Test
    void materialOpenFactAndProjectionIntentCommitTogetherAndReplayAddsNeither() {
        UUID visitId = UUID.randomUUID();
        assertEquals("https://signed.example/object", access.open(ACTOR, AccessLevel.STUDENT, MATERIAL, null,
                null, "DIRECT_LINK", null, null, visitId, NOW));

        Map<String, Object> fact = jdbc.queryForMap(
                "SELECT event_id, visit_id, source FROM public.material_open_fact");
        UUID eventId = (UUID) fact.get("event_id");
        assertEquals(visitId, fact.get("visit_id"));
        assertEquals("DIRECT_LINK", fact.get("source"));
        Map<String, Object> outbox = jdbc.queryForMap("""
                SELECT recovery_epoch, kind, schema_version, producer, source_type, source_id, source_version,
                       event_or_task_id, destination, routing_key, dispatch_no, payload_ref, publish_state
                FROM public.async_outbox
                """);
        assertEquals(EPOCH, outbox.get("recovery_epoch"));
        assertEquals("TASK", outbox.get("kind"));
        assertEquals("1", outbox.get("schema_version"));
        assertEquals("material", outbox.get("producer"));
        assertEquals("statistics_material_open", outbox.get("source_type"));
        assertEquals(eventId, outbox.get("source_id"));
        assertEquals(1L, ((Number) outbox.get("source_version")).longValue());
        assertEquals(eventId, outbox.get("event_or_task_id"));
        assertEquals("project2.task", outbox.get("destination"));
        assertEquals("statistics.material-open", outbox.get("routing_key"));
        assertEquals(1, ((Number) outbox.get("dispatch_no")).intValue());
        assertEquals(eventId.toString(), outbox.get("payload_ref"));
        assertEquals("PENDING", outbox.get("publish_state"));

        assertEquals("https://signed.example/object", access.open(ACTOR, AccessLevel.STUDENT, MATERIAL, null,
                null, "DIRECT_LINK", null, null, visitId, NOW));
        assertEquals(1, count("SELECT count(*) FROM public.material_open_fact"));
        assertEquals(1, count("SELECT count(*) FROM public.async_outbox"));
    }

    @Test
    void fencedRuntimeRollsBackFactAndProjectionIntentTogether() {
        jdbc.update("UPDATE public.async_runtime_state SET gate_state = 'FENCED' WHERE singleton");

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> access.open(ACTOR,
                AccessLevel.STUDENT, MATERIAL, null, null, "DIRECT_LINK", null, null, null, NOW));

        assertEquals(503, failure.statusCode());
        assertEquals("DEPENDENCY_UNAVAILABLE", failure.code());
        assertEquals(0, count("SELECT count(*) FROM public.material_open_fact"));
        assertEquals(0, count("SELECT count(*) FROM public.async_outbox"));
        assertEquals(0, count("SELECT last_seq FROM public.material_open_feed_head WHERE id = 1"));
    }

    @Test
    void aPinnedReferenceRejectsAStaleDisplayedVersionWithoutSigningOrRecordingAFact() {
        UUID nextVersion = UUID.randomUUID();
        UUID nextFile = UUID.randomUUID();
        replaceAvailableWith(nextVersion, nextFile, "v2.pdf");

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> access.openReference(ACTOR,
                AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, VERSION, null, NOW));

        assertEquals("MATERIAL_VERSION_SUPERSEDED", failure.code());
        verify(uploads(), never()).signObject(anyString(), any());
        assertEquals(0, count("SELECT count(*) FROM public.material_open_fact"));
        assertEquals(0, count("SELECT last_seq FROM public.material_open_feed_head WHERE id = 1"));
    }

    @Test
    void aWithdrawCommittedDuringSigningRejectsTheOldOpenWithoutAFact() {
        when(uploads().signObject(anyString(), any())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            transactions.executeWithoutResult(status ->
                    jdbc.update("UPDATE public.material_version SET version_status = 'OFF_SHELF' WHERE id = ?", VERSION));
            return "https://signed.example/object";
        });

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> access.openReference(ACTOR,
                AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW));

        assertEquals("MATERIAL_NOT_PUBLIC", failure.code());
        assertEquals(0, count("SELECT count(*) FROM public.material_open_fact"));
        assertEquals(0, count("SELECT last_seq FROM public.material_open_feed_head WHERE id = 1"));
    }

    @Test
    void aVersionUpgradeCommittedDuringSigningRejectsTheOldVersionOpenWithoutAFact() {
        when(uploads().signObject(anyString(), any())).thenAnswer(invocation -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            transactions.executeWithoutResult(status -> {
                jdbc.update("UPDATE public.material_version SET version_status = 'SUPERSEDED' WHERE id = ?", VERSION);
                insertVersion(MATERIAL, UUID.randomUUID(), UUID.randomUUID(), 2, "AVAILABLE", "v2.pdf");
            });
            return "https://signed.example/object";
        });

        MaterialFailure failure = assertThrows(MaterialFailure.class, () -> access.openReference(ACTOR,
                AccessLevel.STUDENT, COURSE, CONTENT, SECTION, REFERENCE, null, null, NOW));

        assertEquals("MATERIAL_VERSION_SUPERSEDED", failure.code());
        assertEquals(0, count("SELECT count(*) FROM public.material_open_fact"));
    }

    @Test
    void recordTitlesAreAssembledAndReturnRenamedTitleForAnIndependentOpenWithoutCourse() {
        access.open(ACTOR, AccessLevel.STUDENT, MATERIAL, null, null, "DIRECT_LINK", null, null, null, NOW);

        Map<String, Object> fact = jdbc.queryForMap(
                "SELECT source, course_id FROM public.material_open_fact WHERE material_id = ?", MATERIAL);
        assertEquals("DIRECT_LINK", fact.get("source"));
        assertNull(fact.get("course_id"));
        LearningPorts.MaterialRecordTitles titles = recordTitles();
        assertEquals(Map.of(MATERIAL, "Persistence notes"),
                titles.readCurrentTitles(ACTOR, List.of(MATERIAL)));

        assertEquals(1, jdbc.update("UPDATE public.material SET name = ? WHERE id = ?", "Renamed notes", MATERIAL));

        assertEquals(Map.of(MATERIAL, "Renamed notes"),
                titles.readCurrentTitles(ACTOR, List.of(MATERIAL)));
    }

    @Test
    void recordTitlesOmitMissingUnboundAndTakenDownMaterialsIndividually() {
        UUID otherMaterial = UUID.randomUUID();
        UUID otherVersion = UUID.randomUUID();
        UUID otherFile = UUID.randomUUID();
        UUID unboundMaterial = UUID.randomUUID();
        UUID unboundVersion = UUID.randomUUID();
        UUID unboundFile = UUID.randomUUID();
        seedMaterial(otherMaterial, otherVersion, otherFile);
        seedMaterial(unboundMaterial, unboundVersion, unboundFile);
        assertEquals(1, jdbc.update("UPDATE public.material SET name = ? WHERE id = ?", "Other notes", otherMaterial));
        when(ports.activeProjection(any(), any())).thenAnswer(invocation -> {
            List<UUID> requested = invocation.getArgument(1);
            List<CoursePorts.Binding> bindings = new ArrayList<>();
            if (requested.contains(MATERIAL)) {
                bindings.add(new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), MATERIAL));
            }
            if (requested.contains(otherMaterial)) {
                bindings.add(new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(COURSE, CONTENT, SECTION), otherMaterial));
            }
            return new CoursePorts.ActiveProjection(List.of(), bindings, List.of(), List.of());
        });
        UUID missing = UUID.randomUUID();
        List<UUID> requested = List.of(missing, unboundMaterial, MATERIAL, otherMaterial);
        LearningPorts.MaterialRecordTitles titles = recordTitles();

        assertEquals(Map.of(MATERIAL, "Persistence notes", otherMaterial, "Other notes"),
                titles.readCurrentTitles(ACTOR, requested));

        assertEquals(1, jdbc.update("UPDATE public.material_version SET version_status = 'OFF_SHELF' WHERE id = ?",
                VERSION));
        assertEquals(Map.of(otherMaterial, "Other notes"), titles.readCurrentTitles(ACTOR, requested));
    }

    @Test
    void configurableAuthoringLengthsAcceptTextBeyondFormerColumnLimits() {
        String name = "名".repeat(201);
        String note = "文".repeat(501);
        String fileName = "a".repeat(256) + ".png";
        assertEquals(1, jdbc.update("UPDATE public.material SET name = ? WHERE id = ?", name, MATERIAL));
        assertEquals(1, jdbc.update("UPDATE public.material_version SET version_note = ? WHERE id = ?",
                note, VERSION));
        assertEquals(1, jdbc.update("UPDATE public.material_file SET file_name = ? WHERE id = ?", fileName, FILE));
        assertEquals(5, count("""
                SELECT count(*) FROM information_schema.columns WHERE table_schema = 'public'
                AND (table_name, column_name) IN (('material', 'name'), ('material_version', 'version_note'),
                  ('material_file', 'file_name'), ('material_upload_ticket', 'file_name'),
                  ('material_extraction_block', 'unit_ref'))
                AND data_type = 'text'
                """));
    }

    @Test
    void approvalRetryAndVerifiedReceiptRequireTheFrozenIndexDigestOnFreshDatabase() {
        UUID version = UUID.randomUUID();
        UUID file = UUID.randomUUID();
        UUID object = UUID.randomUUID();
        String fingerprint = MaterialExtractions.sha256(file + ":" + object);
        Timestamp timestamp = Timestamp.from(NOW);
        jdbc.update("""
                INSERT INTO public.material_version
                (id, material_id, version_no, version_status, version_note, submitted_at, file_set_fingerprint,
                 created_by, created_at, row_version)
                VALUES (?, ?, 2, 'PENDING_REVIEW', 'v2', ?, ?, ?, ?, 2)
                """, version, MATERIAL, timestamp, fingerprint, ACTOR, timestamp);
        jdbc.update("""
                INSERT INTO public.material_file
                (id, version_id, upload_id, object_id, file_name, media_type, size_bytes, checksum,
                 upload_status, extraction_status, created_at)
                VALUES (?, ?, ?, ?, 'v2.pdf', 'application/pdf', 12, 'checksum', 'CONFIRMED', 'READY', ?)
                """, file, version, UUID.randomUUID(), object, timestamp);
        jdbc.update("""
                INSERT INTO public.material_extraction
                (id, material_version_id, material_id, source_file_set_fingerprint, attempt, extraction_status,
                 content_hash, created_at)
                VALUES (?, ?, ?, ?, 0, 'READY', 'real-content-hash', ?)
                """, UUID.randomUUID(), version, MATERIAL, fingerprint, timestamp);

        transactions.executeWithoutResult(status ->
                reviews.decide(ACTOR, "ADMIN", version, "APPROVE", null, null, NOW));
        assertEquals("APPROVED_PENDING_PUBLICATION", jdbc.queryForObject(
                "SELECT version_status FROM public.material_version WHERE id = ?", String.class, version));
        assertEquals("real-content-hash", jdbc.queryForObject(
                "SELECT index_input_digest FROM public.material_version WHERE id = ?", String.class, version));
        ArgumentCaptor<PublicationPort.Intent> intent = ArgumentCaptor.forClass(PublicationPort.Intent.class);
        verify(tasks).indexWrite(intent.capture(), eq(NOW));
        PublicationPort.Candidate candidate = intent.getValue().candidate();
        assertEquals("real-content-hash", candidate.inputDigest());

        when(publicationPort.lockLatestReceipt(candidate)).thenReturn(Optional.of(new PublicationPort.Receipt(
                new PublicationPort.ExecutionKey(candidate, 1), PublicationPort.Outcome.RETRIES_EXHAUSTED,
                null, "INDEX_DOWN")));
        transactions.executeWithoutResult(status ->
                assertTrue(reviews.recoverVerifiedReceipt(version, NOW)));
        assertEquals("PUBLICATION_FAILED", jdbc.queryForObject(
                "SELECT version_status FROM public.material_version WHERE id = ?", String.class, version));

        when(publicationPort.requestRetry(candidate, "retry-key"))
                .thenReturn(new PublicationPort.ExecutionKey(candidate, 2));
        transactions.executeWithoutResult(status -> {
            var accepted = reviews.requestRetry(version, "retry-key", NOW);
            assertEquals(2, accepted.attempt());
            assertEquals("real-content-hash", candidate.inputDigest());
        });
        assertEquals("APPROVED_PENDING_PUBLICATION", jdbc.queryForObject(
                "SELECT version_status FROM public.material_version WHERE id = ?", String.class, version));

        when(publicationPort.lockLatestReceipt(candidate)).thenReturn(Optional.of(new PublicationPort.Receipt(
                new PublicationPort.ExecutionKey(candidate, 2), PublicationPort.Outcome.VERIFIED,
                new PublicationPort.Verification("gen", 1024, "scope", 1, 1, "digest"), null)));
        transactions.executeWithoutResult(status ->
                assertTrue(reviews.recoverVerifiedReceipt(version, NOW)));
        assertEquals("AVAILABLE", jdbc.queryForObject(
                "SELECT version_status FROM public.material_version WHERE id = ?", String.class, version));
        assertEquals(1L, jdbc.queryForObject(
                "SELECT source_revision FROM public.material WHERE id = ?", Long.class, MATERIAL));
        verify(publicationPort).visibilityChanged();
    }

    @Test
    void databaseRequiresFrozenDigestForPublishedCandidateStates() {
        Timestamp timestamp = Timestamp.from(NOW);
        UUID availableMaterial = UUID.randomUUID();
        UUID failedMaterial = UUID.randomUUID();
        UUID approvedMaterial = UUID.randomUUID();
        for (UUID id : List.of(availableMaterial, failedMaterial, approvedMaterial)) {
            jdbc.update("""
                    INSERT INTO public.material
                    (id, name, current_maintainer_id, restrict_new_binding, created_by, created_at,
                     row_version, source_revision)
                    VALUES (?, 'Constraint notes', ?, false, ?, ?, 0, 0)
                    """, id, ACTOR, ACTOR, timestamp);
        }
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO public.material_version
                (id, material_id, version_no, version_status, version_note, file_set_fingerprint,
                 created_by, created_at, row_version)
                VALUES (?, ?, 1, 'AVAILABLE', 'v', 'fp', ?, ?, 0)
                """, UUID.randomUUID(), availableMaterial, ACTOR, timestamp));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO public.material_version
                (id, material_id, version_no, version_status, version_note, file_set_fingerprint,
                 created_by, created_at, row_version)
                VALUES (?, ?, 1, 'PUBLICATION_FAILED', 'v', 'fp', ?, ?, 0)
                """, UUID.randomUUID(), failedMaterial, ACTOR, timestamp));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update("""
                INSERT INTO public.material_version
                (id, material_id, version_no, version_status, version_note, file_set_fingerprint,
                 created_by, created_at, row_version)
                VALUES (?, ?, 1, 'APPROVED_PENDING_PUBLICATION', 'v', 'fp', ?, ?, 0)
                """, UUID.randomUUID(), approvedMaterial, ACTOR, timestamp));
        assertEquals(1, jdbc.update("""
                INSERT INTO public.material_version
                (id, material_id, version_no, version_status, version_note, file_set_fingerprint,
                 index_input_digest, created_by, created_at, row_version)
                VALUES (?, ?, 1, 'APPROVED_PENDING_PUBLICATION', 'v', 'fp', 'real-content-hash', ?, ?, 0)
                """, UUID.randomUUID(), approvedMaterial, ACTOR, timestamp));
    }

    @Test
    void activationReadsOneAndEightMaterialsWithThreeStatementsEach() {
        List<MaterialPorts.ActivationTarget> batch = new ArrayList<>(targets());
        for (int index = 1; index < 8; index++) {
            UUID id = UUID.randomUUID();
            seedMaterial(id, UUID.randomUUID(), UUID.randomUUID());
            batch.add(new MaterialPorts.ActivationTarget(id, id, CoursePorts.DisplayMode.PDF));
        }
        long single = activationStatementCount(targets());
        long multiple = activationStatementCount(batch);
        assertEquals(List.of(3L, 3L), List.of(single, multiple));
    }

    private long activationStatementCount(List<MaterialPorts.ActivationTarget> batch) {
        var statistics = context.getBean(EntityManagerFactory.class).unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        transactions.executeWithoutResult(status ->
                assertEquals(batch.size(), activation().lockAndValidate(batch).orElseThrow().size()));
        return statistics.getPrepareStatementCount();
    }

    @Test
    void activationUsesFreshEvidenceAfterTheCallerHasLoadedTheEntities() {
        transactions.executeWithoutResult(status -> {
            context.getBean(MaterialRepository.class).require(MATERIAL, false);
            context.getBean(MaterialVersionRepository.class).require(VERSION, false);
            context.getBean(MaterialFileRepository.class).require(FILE, false);
            UUID replacement = UUID.randomUUID();
            String fingerprint = MaterialExtractions.sha256(FILE + ":" + replacement);
            independentTransaction().executeWithoutResult(other -> {
                jdbc.update("UPDATE public.material SET name = 'Updated', source_revision = 2 WHERE id = ?", MATERIAL);
                jdbc.update("UPDATE public.material_version SET file_set_fingerprint = ? WHERE id = ?",
                        fingerprint, VERSION);
                jdbc.update("UPDATE public.material_file SET object_id = ? WHERE id = ?", replacement, FILE);
            });
            var material = activation().lockAndValidate(targets()).orElseThrow().getFirst().material();
            assertEquals("Updated", material.name());
            assertEquals(2L, material.sourceRevision());
            assertEquals(fingerprint, material.fileSetFingerprint());
        });
    }

    @Test
    void activationExcludesAnOriginalThatIsNoLongerConfirmed() {
        transactions.executeWithoutResult(status -> {
            context.getBean(MaterialFileRepository.class).require(FILE, false);
            independentTransaction().executeWithoutResult(other -> jdbc.update(
                    "UPDATE public.material_file SET upload_status = 'REPLACED' WHERE id = ?", FILE));
            assertTrue(activation().lockAndValidate(targets()).isEmpty());
            assertTrue(activation().lockForEvidence(targets()).isEmpty());
            assertTrue(context.getBean(MaterialPortsImpl.class).activeProjection(List.of(MATERIAL)).isEmpty());
        });
    }

    @Test
    void activationRechecksBindingRestrictionEvenWhenMaterialWasAlreadyLoaded() {
        transactions.executeWithoutResult(status -> {
            MaterialRepository repository = context.getBean(MaterialRepository.class);
            assertFalse(repository.require(MATERIAL, false).restrictNewBinding());
            independentTransaction().executeWithoutResult(other -> jdbc.update(
                    "UPDATE public.material SET restrict_new_binding = true WHERE id = ?", MATERIAL));
            assertTrue(activation().lockAndValidate(targets()).isEmpty());
        });
    }

    @Test
    void activationRechecksTheOriginalEvenWhenTheFileWasAlreadyLoaded() {
        transactions.executeWithoutResult(status -> {
            MaterialFileRepository repository = context.getBean(MaterialFileRepository.class);
            assertEquals("application/pdf", repository.require(FILE, false).mediaType());
            independentTransaction().executeWithoutResult(other -> jdbc.update(
                    "UPDATE public.material_file SET media_type = 'image/png' WHERE id = ?", FILE));
            assertTrue(activation().lockAndValidate(targets()).isEmpty());
        });
    }

    @Test
    void withdrawalBeforeActivationInvalidatesTheCachedVersion() {
        transactions.executeWithoutResult(status -> {
            assertTrue(context.getBean(MaterialVersionRepository.class).available(MATERIAL, false).isPresent());
            independentTransaction().executeWithoutResult(other -> withdraw());
            assertTrue(activation().lockAndValidate(targets()).isEmpty());
        });
    }

    @Test
    void activationHoldsBothLocksUntilTheCallerCommits() {
        transactions.executeWithoutResult(status -> {
            var evidence = activation().lockAndValidate(targets()).orElseThrow();
            assertEquals(FILE, evidence.getFirst().fileId());
            assertEquals(VERSION, evidence.getFirst().material().materialVersionId());
            assertLocked("SELECT id FROM public.material WHERE id = ? FOR UPDATE NOWAIT", MATERIAL);
            assertLocked("SELECT id FROM public.material_version WHERE id = ? FOR UPDATE NOWAIT", VERSION);
        });
        independentTransaction().executeWithoutResult(other -> withdraw());
        transactions.executeWithoutResult(status -> assertTrue(activation().lockAndValidate(targets()).isEmpty()));
    }

    @Test
    void qaReadersShareHistoryAndCurrentEvidenceButExcludeWritersUntilCommit() {
        var sources = context.getBean(MaterialSourcePortsAdapter.class);
        when(ports.publiclyBoundMaterials(Set.of(MATERIAL))).thenReturn(Set.of(MATERIAL));
        transactions.executeWithoutResult(status -> {
            sources.lockSources(List.of(VERSION), List.of(MATERIAL));
            assertTrue(activation().lockForEvidence(targets()).isPresent());
            independentTransaction().executeWithoutResult(other -> {
                jdbc.execute("SET LOCAL lock_timeout = '1s'");
                sources.lockSources(List.of(VERSION), List.of(MATERIAL));
                assertTrue(activation().lockForEvidence(targets()).isPresent());
                assertTrue(sources.isOpenable(VERSION).openable());
            });
            assertLocked("SELECT id FROM public.material WHERE id = ? FOR UPDATE NOWAIT", MATERIAL);
            assertLocked("SELECT id FROM public.material_version WHERE id = ? FOR UPDATE NOWAIT", VERSION);
        });
        independentTransaction().executeWithoutResult(other -> withdraw());
        transactions.executeWithoutResult(status -> {
            sources.lockSources(List.of(VERSION), List.of(MATERIAL));
            assertEquals("MATERIAL_OFF_SHELF", sources.isOpenable(VERSION).reasonCode());
            assertTrue(activation().lockForEvidence(targets()).isEmpty());
        });
    }

    @Test
    void qaRechecksVersionAfterReplacementEvenWithAnOldManagedEntity() {
        var sources = context.getBean(MaterialSourcePortsAdapter.class);
        UUID replacement = UUID.randomUUID();
        when(ports.publiclyBoundMaterials(Set.of(MATERIAL))).thenReturn(Set.of(MATERIAL));
        transactions.executeWithoutResult(status -> {
            context.getBean(MaterialVersionRepository.class).require(VERSION, false);
            independentTransaction().executeWithoutResult(other ->
                    replaceAvailableWith(replacement, UUID.randomUUID(), "replacement.pdf"));
            sources.lockSources(List.of(VERSION), List.of(MATERIAL));
            var current = sources.openability(List.of(VERSION, replacement));
            assertEquals("MATERIAL_VERSION_SUPERSEDED", current.get(VERSION).reasonCode());
            assertTrue(current.get(replacement).openable());
            var fresh = activation().lockForEvidence(targets()).orElseThrow().getFirst();
            assertEquals(replacement, fresh.material().materialVersionId());
        });
    }

    @Test
    void qaBatchesProjectionAndHistoryChecksRegardlessOfMaterialCount() {
        List<UUID> materialIds = new ArrayList<>(List.of(MATERIAL));
        List<UUID> versions = new ArrayList<>(List.of(VERSION));
        for (int index = 1; index < 8; index++) {
            UUID parent = UUID.randomUUID();
            UUID version = UUID.randomUUID();
            seedMaterial(parent, version, UUID.randomUUID());
            materialIds.add(parent);
            versions.add(version);
        }
        var sources = context.getBean(MaterialSourcePortsAdapter.class);
        var projections = context.getBean(MaterialPortsImpl.class);
        when(ports.publiclyBoundMaterials(any())).thenReturn(Set.copyOf(materialIds));
        var statistics = context.getBean(EntityManagerFactory.class).unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        for (int size : List.of(1, 8)) {
            var ids = materialIds.subList(0, size);
            var history = versions.subList(0, size);
            statistics.clear();
            transactions.executeWithoutResult(status -> {
                sources.lockSources(history, ids);
                assertTrue(sources.openability(history).values().stream().allMatch(item -> item.openable()));
                assertEquals(ids, projections.activeProjection(ids).stream()
                        .map(MaterialPorts.ActiveMaterial::materialId).toList());
            });
            assertEquals(4L, statistics.getPrepareStatementCount());
        }
    }

    @Test
    void qaLocksCurrentAndHistoricalParentsInPostgresUuidOrderBeforeVersions() throws Exception {
        // This parent sorts before MATERIAL in Java but after it in PostgreSQL.
        UUID history = UUID.fromString("80000000-0000-0000-0000-000000000001");
        UUID version = UUID.randomUUID();
        seedMaterial(history, version, UUID.randomUUID());
        var sources = context.getBean(MaterialSourcePortsAdapter.class);
        String parent = "SELECT id FROM public.material WHERE id = ? FOR UPDATE NOWAIT";
        try (var workers = Executors.newVirtualThreadPerTaskExecutor();
                var blocker = appSource.getConnection();
                var lock = blocker.prepareStatement(parent)) {
            blocker.setAutoCommit(false);
            lock.setObject(1, history);
            try (var row = lock.executeQuery()) {
                assertTrue(row.next());
            }
            var reader = workers.submit(() -> transactions.executeWithoutResult(status -> {
                sources.lockSources(List.of(version), List.of(MATERIAL));
                assertLocked(parent, MATERIAL);
                assertLocked(parent, history);
                assertLocked("SELECT id FROM public.material_version WHERE id = ? FOR UPDATE NOWAIT", version);
            }));
            try {
                awaitBlockedReader(blocker);
                assertLocked(parent, MATERIAL);
                assertEquals(version, jdbc.queryForObject(
                        "SELECT id FROM public.material_version WHERE id = ? FOR UPDATE NOWAIT", UUID.class, version));
            } finally {
                blocker.rollback();
            }
            reader.get(10, TimeUnit.SECONDS);
        }
    }

    private static void awaitBlockedReader(Connection blocker) throws SQLException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try (var probe = blocker.prepareStatement("""
                SELECT EXISTS (SELECT FROM pg_locks WHERE NOT granted
                    AND pg_backend_pid() = ANY(pg_blocking_pids(pid)))
                """)) {
            do {
                try (var row = probe.executeQuery()) {
                    if (row.next() && row.getBoolean(1)) {
                        return;
                    }
                }
                Thread.sleep(10);
            } while (System.nanoTime() < deadline);
        }
        throw new AssertionError("QA did not wait for the historical material");
    }

    private void assertLocked(String sql, UUID id) {
        try (var connection = appSource.getConnection();
                var statement = connection.prepareStatement(sql)) {
            statement.setObject(1, id);
            SQLException conflict = assertThrows(SQLException.class, statement::execute);
            assertEquals("55P03", conflict.getSQLState());
        } catch (SQLException failure) {
            throw new AssertionError(failure);
        }
    }

    private void withdraw() {
        jdbc.queryForObject("SELECT id FROM public.material WHERE id = ? FOR UPDATE NOWAIT", UUID.class, MATERIAL);
        assertEquals(1, jdbc.update("UPDATE public.material_version SET version_status = 'OFF_SHELF' WHERE id = ?",
                VERSION));
    }

    private TransactionTemplate independentTransaction() {
        var transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return transaction;
    }

    private MaterialPorts.CourseActivation activation() {
        return context.getBean(MaterialPorts.CourseActivation.class);
    }

    private LearningPorts.MaterialRecordTitles recordTitles() {
        return context.getBean(LearningPorts.MaterialRecordTitles.class);
    }

    private static List<MaterialPorts.ActivationTarget> targets() {
        return List.of(new MaterialPorts.ActivationTarget(MATERIAL, MATERIAL, CoursePorts.DisplayMode.PDF));
    }

    private MaterialUploads uploads() {
        return context.getBean(MaterialUploads.class);
    }

    private static AnnotationConfigApplicationContext materialContext(PGSimpleDataSource source) {
        var application = new AnnotationConfigApplicationContext();
        application.getEnvironment().getPropertySources().addFirst(new MapPropertySource("material-it", Map.of(
                "spring.flyway.enabled", "false", "spring.jpa.hibernate.ddl-auto", "none")));
        application.registerBean(PGSimpleDataSource.class, () -> source);
        application.register(JpaConfiguration.class, MaterialRepository.class, MaterialVersionRepository.class,
                MaterialFileRepository.class, MaterialOpenFactRepository.class, MaterialOpenFeedHeadRepository.class,
                MaterialExtractionRepository.class, MaterialExtractionBlockRepository.class, MaterialPortsImpl.class,
                MaterialRecordTitlesAdapter.class, MaterialReviewRepository.class, MaterialChangeLogRepository.class,
                MaterialObjectRepository.class, JpaRuntimeStateStore.class, PostgresOutboxNotification.class,
                JpaOutboxStore.class, MaterialOpenProjectionOutbox.class, MaterialSourcePortsAdapter.class,
                MaterialExtractionImageRepository.class, MaterialExtractionBlockImageRepository.class);
        application.registerBean(MaterialObjectStorage.class, () -> mock(MaterialObjectStorage.class));
        MaterialUploads uploads = mock(MaterialUploads.class);
        CoursePorts ports = mock(CoursePorts.class);
        MaterialVersions versions = mock(MaterialVersions.class);
        MaterialExtractions extractionTasks = mock(MaterialExtractions.class);
        PublicationPort publications = mock(PublicationPort.class);
        MaterialTasks materialTasks = mock(MaterialTasks.class);
        application.registerBean(CoursePorts.class, () -> ports);
        application.registerBean(MaterialUploads.class, () -> uploads);
        application.registerBean(MaterialVersions.class, () -> versions);
        application.registerBean(PublicationPort.class, () -> publications);
        application.registerBean(MaterialTasks.class, () -> materialTasks);
        application.registerBean(MaterialJointReviews.class, () -> new MaterialJointReviews(
                application.getBean(MaterialRepository.class), application.getBean(MaterialVersionRepository.class),
                application.getBean(MaterialFileRepository.class), application.getBean(MaterialReviewRepository.class),
                application.getBean(MaterialExtractionRepository.class), extractionTasks,
                application.getBean(MaterialObjectRepository.class), materialTasks, publications, versions));
        application.registerBean(MaterialReviews.class, () -> new MaterialReviews(
                application.getBean(MaterialRepository.class), application.getBean(MaterialVersionRepository.class),
                application.getBean(MaterialFileRepository.class), application.getBean(MaterialReviewRepository.class),
                application.getBean(MaterialExtractionRepository.class), versions,
                application.getBean(MaterialChangeLogRepository.class), publications,
                application.getBean(MaterialObjectRepository.class), materialTasks));
        application.registerBean(MaterialAccess.class, () -> new MaterialAccess(
                application.getBean(MaterialRepository.class), application.getBean(MaterialVersionRepository.class),
                application.getBean(MaterialFileRepository.class), application.getBean(MaterialOpenFactRepository.class),
                application.getBean(MaterialOpenFeedHeadRepository.class), uploads, ports,
                application.getBean(PlatformTransactionManager.class),
                application.getBean(MaterialOpenProjectionOutbox.class)));
        application.refresh();
        return application;
    }

    private static void seedMaterial(UUID materialId, UUID versionId, UUID fileId) {
        Timestamp timestamp = Timestamp.from(NOW);
        jdbc.update("""
                INSERT INTO public.material
                (id, name, current_maintainer_id, restrict_new_binding, created_by, created_at, row_version, source_revision)
                VALUES (?, 'Persistence notes', ?, false, ?, ?, 0, 0)
                """, materialId, ACTOR, ACTOR, timestamp);
        insertVersion(materialId, versionId, fileId, 1, "AVAILABLE", "notes.pdf");
    }

    private static void insertVersion(UUID materialId, UUID versionId, UUID fileId, int versionNo,
            String versionStatus, String fileName) {
        Timestamp timestamp = Timestamp.from(NOW);
        if (versionId == null) {
            return;
        }
        if (fileId == null || fileName == null) {
            jdbc.update("""
                    INSERT INTO public.material_version
                    (id, material_id, version_no, version_status, version_note, created_by, created_at, row_version)
                    VALUES (?, ?, ?, ?, 'v', ?, ?, 0)
                    """, versionId, materialId, versionNo, versionStatus, ACTOR, timestamp);
            return;
        }
        UUID objectId = UUID.randomUUID();
        String fingerprint = MaterialExtractions.sha256(fileId + ":" + objectId);
        jdbc.update("""
                INSERT INTO public.material_version
                (id, material_id, version_no, version_status, version_note, file_set_fingerprint, index_input_digest,
                 created_by, created_at, row_version)
                VALUES (?, ?, ?, ?, 'v', ?, 'content-hash', ?, ?, 0)
                """, versionId, materialId, versionNo, versionStatus, fingerprint, ACTOR, timestamp);
        jdbc.update("""
                INSERT INTO public.material_file
                (id, version_id, upload_id, object_id, file_name, media_type, size_bytes, checksum,
                 upload_status, extraction_status, created_at)
                VALUES (?, ?, ?, ?, ?, 'application/pdf', 12, 'checksum', 'CONFIRMED', 'READY', ?)
                """, fileId, versionId, UUID.randomUUID(), objectId, fileName, timestamp);
    }

    private static void replaceAvailableWith(UUID versionId, UUID fileId, String fileName) {
        jdbc.update("UPDATE public.material_version SET version_status = 'SUPERSEDED' WHERE id = ?", VERSION);
        insertVersion(MATERIAL, versionId, fileId, 2, "AVAILABLE", fileName);
    }

    private static int count(String sql) {
        Number value = jdbc.queryForObject(sql, Number.class);
        return value == null ? 0 : value.intValue();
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

    private static PGSimpleDataSource source(String url, String username, String password) {
        var source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(username);
        source.setPassword(password);
        return source;
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EnableTransactionManagement
    @EntityScan(basePackages = {"io.github.iy88.project2.material", "io.github.iy88.project2.postgresql"})
    static class JpaConfiguration { }
}
