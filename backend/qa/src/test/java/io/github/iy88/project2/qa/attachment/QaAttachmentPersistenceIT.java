package io.github.iy88.project2.qa.attachment;

import io.github.iy88.project2.contracts.course.CoursePorts;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.ContentImageExtractor;
import io.github.iy88.project2.contracts.course.ContentTextExtractor;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaSessionAttachmentTestConfiguration;
import io.github.iy88.project2.qa.QaViews;
import io.github.iy88.project2.qa.access.QaDependencyAccess;
import io.github.iy88.project2.qa.rag.QaMediaPort;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Exercises the 02 attachment lifecycle, on-demand extraction and cleanup against a disposable
 * PostgreSQL database using the formal Flyway migrations. Storage stays an in-memory double.
 */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class QaAttachmentPersistenceIT {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-000000000081");
    private static final UUID SESSION = UUID.fromString("00000000-0000-4000-8000-000000000082");
    private static final UUID OTHER_SESSION = UUID.fromString("00000000-0000-4000-8000-000000000083");
    private static final Instant NOW = Instant.parse("2026-12-21T05:00:00Z");
    private static final Instant OSS_EXPIRY = Instant.parse("2027-01-21T00:00:00Z");
    private static final byte[] IMAGE = {(byte) 0x89, 0x50, 0x4E, 0x47, 1};

    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);
    private final Clock clock = mock(Clock.class);
    private JdbcTemplate adminJdbc;
    private JdbcTemplate jdbc;
    private String database;
    private AnnotationConfigApplicationContext context;
    private QaAttachmentService service;
    private QaAttachmentExtractionService extraction;
    private QaAttachmentCleanup cleanup;
    private InMemoryStorage storage;
    private ContentTextExtractor textExtractor;
    private volatile ContentImageExtractor imageExtractor;

    @BeforeEach
    void setUp() throws Exception {
        AdminSettings admin = AdminSettings.load(Path.of(System.getProperty("it.dbInitEnvFile")));
        database = "sk_i03_02_attachment_" + UUID.randomUUID().toString().replace("-", "");
        adminJdbc = new JdbcTemplate(admin.source(admin.database()));
        adminJdbc.execute("CREATE DATABASE " + database);
        PGSimpleDataSource source = admin.source(database);
        Flyway.configure().dataSource(source).defaultSchema("public").load().migrate();
        jdbc = new JdbcTemplate(source);
        jdbc.update("""
                INSERT INTO public.async_runtime_state (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (TRUE, 'OPEN', ?, 'test')
                """, UUID.randomUUID());
        jdbc.update("""
                INSERT INTO public.qa_session (id, owner_id, origin_type, origin_snapshot)
                VALUES (?, ?, 'DIRECT', '{"type":"DIRECT","titleSnapshots":{}}')
                """, SESSION, ACTOR);
        storage = new InMemoryStorage();
        QaPorts.QaReadPort readPort = mock(QaPorts.QaReadPort.class);
        QaViews.SessionSnapshot snapshot = new QaViews.SessionSnapshot(SESSION, null, "1", "1", null, null, null, null, List.of(), List.of(), QaViews.ContextUsage.unavailable(), List.of(), null, null, null);
        when(readPort.readOwnedSnapshot(ACTOR, SESSION, null)).thenReturn(snapshot);
        textExtractor = mock(ContentTextExtractor.class);
        imageExtractor = (fileName, mediaType, bytes) -> ContentImageExtractor.Result.empty();
        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("qa-attachment-it", Map.of(
                        "spring.flyway.enabled", "false",
                        "spring.jpa.hibernate.ddl-auto", "none",
                        "spring.jpa.open-in-view", "false",
                        "spring.jpa.database-platform", "org.hibernate.dialect.PostgreSQLDialect",
                        "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> source);
        context.registerBean(QaPorts.QaReadPort.class, () -> readPort);
        context.register(QaSessionAttachmentTestConfiguration.class);
        context.registerBean(QaAttachmentStorage.class, () -> storage);
        context.register(QaAttachmentTasks.class, JpaOutboxStore.class, JpaRuntimeStateStore.class,
                PostgresOutboxNotification.class);
        context.registerBean(ContentTextExtractor.class, () -> textExtractor);
        context.registerBean(ContentImageExtractor.class,
                () -> (fileName, mediaType, bytes) -> imageExtractor.extract(fileName, mediaType, bytes));
        when(clock.instant()).thenAnswer(ignored -> now.get());
        when(clock.getZone()).thenReturn(ZoneOffset.UTC);
        context.registerBean(Clock.class, () -> clock);
        context.register(JpaConfiguration.class, QaAttachmentRepository.class, QaAttachmentObjectRepository.class,
                QaAttachmentUploadRepository.class, QaAttachmentExtractionRepository.class,
                QaAttachmentTextSegmentRepository.class, QaAttachmentImageRepository.class,
                QaAttachmentService.class, QaAttachmentLifecycle.class, QaAttachmentExtractionService.class,
                QaAttachmentCleanup.class,
                QaAttachmentPorts.class, QaAttachmentOrphanCleanup.class);
        context.refresh();
        service = context.getBean(QaAttachmentService.class);
        extraction = context.getBean(QaAttachmentExtractionService.class);
        cleanup = context.getBean(QaAttachmentCleanup.class);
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
    void confirmsOpensRejectsOtherSessionsAndExpiresAgainstRealPostgres() {
        byte[] content = "attachment text".getBytes(StandardCharsets.UTF_8);
        QaAttachmentService.UploadTicket ticket = begin("notes.txt", "text/plain", content);
        storage.put("text/plain", content);
        QaViews.AttachmentView view = service.confirmUpload(ACTOR, SESSION, ticket.uploadId());

        assertThat(view.availability()).isEqualTo("AVAILABLE");
        assertThat(service.confirmUpload(ACTOR, SESSION, ticket.uploadId()).attachmentId())
                .isEqualTo(view.attachmentId());
        assertThat(service.openAttachment(ACTOR, SESSION, view.attachmentId()))
                .contains("signed.example.test");
        assertThat(count("qa_attachment")).isEqualTo(1);
        assertThat(count("qa_attachment_object")).isEqualTo(1);
        assertThat(count("qa_attachment_upload")).isEqualTo(1);

        assertThatThrownBy(() -> service.openAttachment(ACTOR, OTHER_SESSION, view.attachmentId()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.statusCode()).isEqualTo(404));
        jdbc.update("UPDATE qa_attachment SET stored_at = ?, expires_at = ? WHERE id = ?",
                java.sql.Timestamp.from(NOW.minusSeconds(100)), java.sql.Timestamp.from(NOW.minusSeconds(1)),
                view.attachmentId());
        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, view.attachmentId()))
                .isInstanceOfSatisfying(QaAttachmentFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(410);
                    assertThat(failure.code()).isEqualTo("ATTACHMENT_EXPIRED");
                });
    }

    @Test
    void confirmedMissingOriginalIsDistinctFromLifecycleExpiry() {
        byte[] content = "lost file".getBytes(StandardCharsets.UTF_8);
        var ticket = begin("lost.txt", "text/plain", content);
        storage.put("text/plain", content);
        UUID id = service.confirmUpload(ACTOR, SESSION, ticket.uploadId()).attachmentId();
        storage.delete(storage.lastKey);
        var access = attachmentDependencyAccess();
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        var set = new QaPorts.DependencySet(ACTOR, SESSION, List.of(), Set.of(id), Set.of(id));
        tx.executeWithoutResult(status -> {
            assertThat(access.probe(set).newAttachmentStorageMissing()).isTrue();
            status.setRollbackOnly();
        });
        var history = new QaPorts.DependencySet(ACTOR, SESSION, List.of(), Set.of(id));
        var stamp = access.probe(history);
        var check = tx.execute(status -> access.validateLockedDependenciesInTx(history, stamp));
        assertThat(check.state()).isEqualTo(QaPorts.DependencyState.INVALID);
        var ports = context.getBean(QaAttachmentPorts.class);
        var ref = ports.readForSnapshot(ACTOR, SESSION, List.of(id)).getFirst();
        assertThat(ref.availabilityAt(NOW)).isEqualTo("MISSING");
        assertThatThrownBy(() -> service.openAttachment(ACTOR, SESSION, id))
                .isInstanceOfSatisfying(QaAttachmentFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("ATTACHMENT_MISSING"));
    }

    @Test
    void lifecycleMetadataControlsConfirmationReplayAndHistoryAcrossAllMediaTypes() throws IOException {
        var ports = context.getBean(QaAttachmentPorts.class);
        for (var sample : AttachmentSamples.supported()) {
            for (Instant expiry : new Instant[] {OSS_EXPIRY, null}) {
                var ticket = begin(sample.name(), sample.type(), sample.content());
                storage.reportedExpiry = expiry;
                storage.put(sample.type(), sample.content());
                var view = service.confirmUpload(ACTOR, SESSION, ticket.uploadId());
                assertThat(view.expiresAt()).as(sample.name()).isEqualTo(expiry);
                assertThat(view.availability()).isEqualTo("AVAILABLE");
                assertThat(service.confirmUpload(ACTOR, SESSION, ticket.uploadId()).expiresAt()).isEqualTo(expiry);
                assertThat(service.openAttachment(ACTOR, SESSION, view.attachmentId())).contains("signed.example.test");
                var history = ports.readForSnapshot(ACTOR, SESSION, List.of(view.attachmentId()));
                assertThat(history).singleElement().satisfies(ref -> assertThat(ref.expiresAt()).isEqualTo(expiry));
            }
        }
    }

    @Test
    void previewRetainsEarlierCutoffWhenOssHeaderDisappearsOrReportsLaterDate() {
        byte[] bytes = AttachmentSamples.rawPdf(1);
        var ticket = begin("a.pdf", "application/pdf", bytes);
        storage.put("application/pdf", bytes);
        storage.reportedExpiry = NOW.plusSeconds(86_400);
        var view = service.confirmUpload(ACTOR, SESSION, ticket.uploadId());
        assertThat(view.expiresAt()).isEqualTo(storage.reportedExpiry);
        Instant earlier = NOW.plusSeconds(120);
        for (Instant revised : new Instant[] {earlier, null, OSS_EXPIRY}) {
            storage.reportedExpiry = revised;
            service.openAttachment(ACTOR, SESSION, view.attachmentId());
            assertThat(service.confirmUpload(ACTOR, SESSION, ticket.uploadId()).expiresAt()).isEqualTo(earlier);
        }
        var ports = context.getBean(QaAttachmentPorts.class);
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        tx.executeWithoutResult(status -> ports.revokeForSessionInTx(SESSION, NOW));
        assertThat(jdbc.queryForObject("SELECT revoked AND expires_at = ? FROM qa_attachment WHERE id = ?",
                Boolean.class, Timestamp.from(earlier), view.attachmentId())).isTrue();
        assertThat(cleanup.cleanupExpiredAttachments(NOW, 10)).isEqualTo(1);
        assertThat(storage.size()).isZero();
    }

    @Test
    void earlierOssCutoffRejectsNewAndHistoricalUseWithReadyCacheAndOriginalStillPresent() {
        byte[] bytes = "already extracted".getBytes(StandardCharsets.UTF_8);
        var ticket = begin("notes.txt", "text/plain", bytes);
        storage.put("text/plain", bytes);
        var view = service.confirmUpload(ACTOR, SESSION, ticket.uploadId());
        UUID attachmentId = view.attachmentId();
        var ref = new QaPorts.AttachmentRef(attachmentId, view.filename(), view.mediaType(), view.sizeBytes(),
                view.expiresAt(), true, objectId(attachmentId));
        var budget = new QaMediaPort.MediaBudget(4, 1024, 4096);
        assertThat(extraction.prepareMedia(ACTOR, SESSION, List.of(ref), budget).textSegments()).hasSize(1);

        var access = attachmentDependencyAccess();
        var historical = new QaPorts.DependencySet(ACTOR, SESSION, List.of(), Set.of(attachmentId));
        var selection = new QaPorts.DependencySet(ACTOR, SESSION, List.of(), Set.of(attachmentId),
                Set.of(attachmentId));
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        storage.failProbe = true;
        assertThatThrownBy(() -> access.probe(historical)).isInstanceOfSatisfying(QaAttachmentFailure.class,
                failure -> assertThat(failure.statusCode()).isEqualTo(503));
        assertThat(service.confirmUpload(ACTOR, SESSION, ticket.uploadId()).expiresAt()).isEqualTo(OSS_EXPIRY);

        storage.failProbe = false;
        Instant earlier = NOW.plusSeconds(120);
        storage.reportedExpiry = earlier;
        now.set(earlier);
        var observed = access.probe(selection);
        var selected = tx.execute(status -> access.validateLockedDependenciesInTx(selection, observed));
        assertThat(selected).isEqualTo(new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID,
                        QaPorts.DependencyResult.NEW_ATTACHMENT_UNAVAILABLE));

        storage.reportedExpiry = null;
        var missingHeader = access.probe(historical);
        var locked = tx.execute(status -> access.validateLockedDependenciesInTx(historical, missingHeader));
        assertThat(locked).isEqualTo(new QaPorts.DependencyResult(QaPorts.DependencyState.INVALID,
                "ATTACHMENT_UNAVAILABLE"));
        assertThat(service.confirmUpload(ACTOR, SESSION, ticket.uploadId()).expiresAt()).isEqualTo(earlier);
        var media = extraction.prepareMedia(ACTOR, SESSION, List.of(ref), budget);
        assertThat(media.textSegments()).isEmpty();
        assertThat(media.missing()).extracting(QaMediaPort.MissingMedia::reason).containsExactly("ATTACHMENT_EXPIRED");
        assertThat(storage.size()).isEqualTo(1);
        assertThat(count("qa_attachment_extraction")).isEqualTo(1);
    }

    @Test
    void concurrentBeginRequestsReuseOneUploadRow() throws Exception {
        UUID requestId = UUID.randomUUID();
        QaAttachmentService.BeginUpload request = request(requestId, "race.txt", "text/plain",
                "race body".getBytes(StandardCharsets.UTF_8));
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<QaAttachmentService.UploadTicket> first = pool.submit(() -> {
                start.await();
                return service.beginUpload(ACTOR, SESSION, request);
            });
            Future<QaAttachmentService.UploadTicket> second = pool.submit(() -> {
                start.await();
                return service.beginUpload(ACTOR, SESSION, request);
            });
            start.countDown();
            QaAttachmentService.UploadTicket one = first.get(10, TimeUnit.SECONDS);
            QaAttachmentService.UploadTicket two = second.get(10, TimeUnit.SECONDS);
            assertThat(one.uploadId()).isEqualTo(two.uploadId());
            assertThat(count("qa_attachment_upload")).isEqualTo(1);
            assertThat(count("qa_attachment_object")).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void extractsOnceReusesReadyResultAndCleanupCascades() {
        byte[] content = "hello extraction".getBytes(StandardCharsets.UTF_8);
        QaAttachmentService.UploadTicket ticket = begin("notes.txt", "text/plain", content);
        storage.put("text/plain", content);
        QaViews.AttachmentView view = service.confirmUpload(ACTOR, SESSION, ticket.uploadId());
        QaPorts.AttachmentRef ref = new QaPorts.AttachmentRef(view.attachmentId(), view.filename(), view.mediaType(), view.sizeBytes(), view.expiresAt(), true, UUID.randomUUID());
        QaMediaPort.MediaBudget budget = new QaMediaPort.MediaBudget(4, 1024, 4096);

        QaMediaPort.PreparedMedia first = extraction.prepareMedia(ACTOR, SESSION, List.of(ref), budget);
        assertThat(first.textSegments()).singleElement().satisfies(segment -> {
            assertThat(segment.attachmentId()).isEqualTo(view.attachmentId());
            assertThat(segment.filename()).isEqualTo("notes.txt");
            assertThat(segment.text()).isEqualTo("hello extraction");
        });
        assertThat(first.missing()).isEmpty();
        assertThat(count("qa_attachment_extraction")).isEqualTo(1);
        assertThat(count("qa_attachment_text_segment")).isEqualTo(1);

        QaMediaPort.PreparedMedia second = extraction.prepareMedia(ACTOR, SESSION, List.of(ref), budget);
        assertThat(second.textSegments()).singleElement()
                .satisfies(segment -> assertThat(segment.text()).isEqualTo("hello extraction"));
        assertThat(count("qa_attachment_extraction")).isEqualTo(1);
        assertThat(count("qa_attachment_text_segment")).isEqualTo(1);

        cleanup.processAttachmentCleanup(view.attachmentId(), OSS_EXPIRY.plusSeconds(1));
        assertThat(count("qa_attachment_extraction")).isZero();
        assertThat(count("qa_attachment_text_segment")).isZero();
        assertThat(count("qa_attachment_image")).isZero();
        assertThat(count("qa_attachment")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT object_missing_at IS NOT NULL FROM qa_attachment WHERE id = ?",
                Boolean.class, view.attachmentId())).isFalse();
        assertThat(jdbc.queryForObject("SELECT object_state FROM qa_attachment_object WHERE id = ?",
                String.class, objectId(view.attachmentId()))).isEqualTo("CONFIRMED");
        assertThat(storage.size()).isEqualTo(1);
    }

    @Test
    void revokesSessionAttachmentsAndCleanupDeletesDerivedObject() {
        byte[] content = "session revoke extraction".getBytes(StandardCharsets.UTF_8);
        QaAttachmentService.UploadTicket ticket = begin("revoke.txt", "text/plain", content);
        storage.put("text/plain", content);
        QaViews.AttachmentView view = service.confirmUpload(ACTOR, SESSION, ticket.uploadId());
        QaPorts.AttachmentRef ref = new QaPorts.AttachmentRef(view.attachmentId(), view.filename(), view.mediaType(), view.sizeBytes(), view.expiresAt(), true, UUID.randomUUID());
        extraction.prepareMedia(ACTOR, SESSION, List.of(ref), new QaMediaPort.MediaBudget(4, 1024, 4096));
        UUID extractionId = jdbc.queryForObject(
                "SELECT id FROM qa_attachment_extraction WHERE attachment_id = ?", UUID.class,
                view.attachmentId());
        byte[] derived = new byte[] {1, 2, 3, 4};
        UUID derivedObjectId = UUID.randomUUID();
        String derivedKey = "qa/attachment/derived/" + derivedObjectId;
        storage.putKey(derivedKey, "image/png", derived);
        String derivedChecksum = sha256(derived);
        jdbc.update("""
                INSERT INTO qa_attachment_object
                    (id, immutable_key, media_type, size_bytes, checksum, object_state, created_at)
                VALUES (?, ?, 'image/png', ?, ?, 'CONFIRMED', ?)
                """, derivedObjectId, derivedKey, derived.length, derivedChecksum,
                java.sql.Timestamp.from(NOW));
        UUID imageId = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO qa_attachment_image
                    (id, extraction_id, ordinal, unit_type, unit_ref, image_ordinal, kind,
                     media_type, checksum, object_id)
                VALUES (?, ?, 0, 'IMAGE', 'fixture=1', 0, 'DERIVED', 'image/png', ?, ?)
                """, imageId, extractionId, derivedChecksum, derivedObjectId);

        QaAttachmentPorts ports = context.getBean(QaAttachmentPorts.class);
        TransactionTemplate transactions = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        transactions.executeWithoutResult(status -> ports.revokeForSessionInTx(SESSION, NOW.plusSeconds(1)));
        assertThat(jdbc.queryForObject(
                "SELECT revoked FROM qa_attachment WHERE id = ?", Boolean.class, view.attachmentId())).isTrue();
        assertThat(jdbc.queryForObject("SELECT expires_at FROM qa_attachment WHERE id = ?",
                Timestamp.class, view.attachmentId())).isEqualTo(Timestamp.from(view.expiresAt()));

        cleanup.processAttachmentCleanup(view.attachmentId(), NOW.plusSeconds(2));
        assertThat(count("qa_attachment_extraction")).isZero();
        assertThat(count("qa_attachment_text_segment")).isZero();
        assertThat(count("qa_attachment_image")).isZero();
        assertThat(jdbc.queryForObject(
                "SELECT object_state FROM qa_attachment_object WHERE id = ?", String.class,
                objectId(view.attachmentId()))).isEqualTo("DELETED");
        assertThat(jdbc.queryForObject(
                "SELECT object_state FROM qa_attachment_object WHERE id = ?", String.class,
                derivedObjectId)).isEqualTo("DELETED");
        assertThat(storage.size()).isZero();
    }

    @Test
    void pdfDerivedImagesPersistReuseAndCleanEvenAfterOriginalMarkedMissing() {
        byte[] pdf = "%PDF-1.4\n1 0 obj<</Type /Page /Parent 2 0 R>>endobj\n%%EOF\n"
                .getBytes(StandardCharsets.UTF_8);
        byte[] png = new byte[] {(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 9, 8, 7};
        QaAttachmentService.UploadTicket ticket = begin("diagram.pdf", "application/pdf", pdf);
        storage.put("application/pdf", pdf);
        QaViews.AttachmentView view = service.confirmUpload(ACTOR, SESSION, ticket.uploadId());
        imageExtractor = (fileName, mediaType, bytes) -> new ContentImageExtractor.Result(List.of(
                new ContentImageExtractor.ExtractedImage("PAGE", "p=3", 1, "image/png", png, sha256(png))));
        when(textExtractor.extract("diagram.pdf", "application/pdf", pdf)).thenReturn(
                new ContentTextExtractor.Result("test-text", "1", List.of(new ContentTextExtractor.Unit("PAGE", "p=3", "page three text"))));

        QaPorts.AttachmentRef ref = new QaPorts.AttachmentRef(view.attachmentId(), view.filename(), view.mediaType(), view.sizeBytes(), view.expiresAt(), true, UUID.randomUUID());
        QaMediaPort.MediaBudget budget = new QaMediaPort.MediaBudget(4, 1024 * 1024, 4 * 1024 * 1024);
        QaMediaPort.PreparedMedia first = extraction.prepareMedia(ACTOR, SESSION, List.of(ref), budget);
        QaMediaPort.PreparedMedia second = extraction.prepareMedia(ACTOR, SESSION, List.of(ref), budget);

        assertThat(first.missing()).isEmpty();
        assertThat(first.images()).singleElement().satisfies(image -> {
            assertThat(image.attachmentId()).isEqualTo(view.attachmentId());
            assertThat(image.mediaType()).isEqualTo("image/png");
            assertThat(image.locator()).isEqualTo("p=3");
            assertThat(image.content()).containsExactly(png);
        });
        assertThat(second.images()).hasSize(1);
        verify(textExtractor, times(1)).extract("diagram.pdf", "application/pdf", pdf);
        assertThat(count("qa_attachment_extraction")).isEqualTo(1);
        assertThat(count("qa_attachment_image")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT kind FROM qa_attachment_image", String.class))
                .isEqualTo("DERIVED");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM qa_attachment_object WHERE object_state = 'CONFIRMED'
                """, Integer.class)).isEqualTo(2);

        // Simulate the lifecycle deleting the original before the next probe.
        storage.objects.remove(storage.lastKey);
        jdbc.update("UPDATE qa_attachment SET object_missing_at = ? WHERE id = ?",
                java.sql.Timestamp.from(NOW.plusSeconds(5)), view.attachmentId());
        cleanup.processAttachmentCleanup(view.attachmentId(), NOW.plusSeconds(10));
        assertThat(count("qa_attachment_extraction")).isZero();
        assertThat(count("qa_attachment_text_segment")).isZero();
        assertThat(count("qa_attachment_image")).isZero();
        assertThat(count("qa_attachment")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT object_state FROM qa_attachment_object WHERE id <> ?",
                String.class, objectId(view.attachmentId())))
                .isEqualTo("DELETED");
        assertThat(storage.size()).isZero();
    }

    @Test
    void orphanCleanupDeletesOnlyUnreferencedPendingObjects() {
        byte[] derived = new byte[] {5, 6, 7, 8};
        UUID orphanId = UUID.randomUUID();
        String orphanKey = "qa/attachment/derived/" + orphanId;
        storage.putKey(orphanKey, "image/png", derived);
        jdbc.update("""
                INSERT INTO qa_attachment_object
                    (id, immutable_key, media_type, size_bytes, checksum, object_state, created_at)
                VALUES (?, ?, 'image/png', ?, ?, 'CLEANUP_PENDING', ?)
                """, orphanId, orphanKey, derived.length, sha256(derived),
                java.sql.Timestamp.from(NOW.minusSeconds(3600)));

        QaAttachmentService.UploadTicket ticket = begin("live.txt", "text/plain", derived);
        storage.put("text/plain", derived);
        QaViews.AttachmentView live = service.confirmUpload(ACTOR, SESSION, ticket.uploadId());
        UUID liveObjectId = objectId(live.attachmentId());

        QaAttachmentOrphanCleanup orphans = context.getBean(QaAttachmentOrphanCleanup.class);
        assertThat(orphans.candidates(NOW, 10)).contains(orphanId).doesNotContain(liveObjectId);

        cleanup.processObjectCleanup(orphanId, NOW);
        cleanup.processObjectCleanup(liveObjectId, NOW);
        assertThat(jdbc.queryForObject("SELECT object_state FROM qa_attachment_object WHERE id = ?",
                String.class, orphanId)).isEqualTo("DELETED");
        assertThat(jdbc.queryForObject("SELECT object_state FROM qa_attachment_object WHERE id = ?",
                String.class, liveObjectId)).isEqualTo("CONFIRMED");
        assertThat(storage.size()).isEqualTo(1);
    }

    @Test
    void cleanupClaimBlocksPublishWhileProviderDeleteIsRunning() throws Exception {
        QaPorts.AttachmentRef document = prepareDocumentWithImage();
        CountDownLatch putEntered = new CountDownLatch(1);
        CountDownLatch releasePut = new CountDownLatch(1);
        CountDownLatch deleteEntered = new CountDownLatch(1);
        CountDownLatch releaseDelete = new CountDownLatch(1);
        storage.afterDerivedPut = () -> waitAt(putEntered, releasePut);
        storage.beforeNextDelete.set(() -> waitAt(deleteEntered, releaseDelete));
        Instant due = NOW.plus(QaAttachmentCleanup.DERIVED_CLEANUP_DELAY);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> publisher = pool.submit(() -> extractDocument(document));
            try {
                assertThat(putEntered.await(5, TimeUnit.SECONDS)).isTrue();
                UUID derived = stagedObjectWithIntent(due);
                Future<?> cleaner = pool.submit(() -> cleanup.processObjectCleanup(derived, due));
                assertThat(deleteEntered.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(objectState(derived)).isEqualTo("CLEANUP_CLAIMED");
                assertThat(storage.size()).isEqualTo(2);
                releasePut.countDown();
                assertThatThrownBy(() -> publisher.get(5, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(QaAttachmentFailure.class);
                releaseDelete.countDown();
                cleaner.get(5, TimeUnit.SECONDS);
                assertThat(objectState(derived)).isEqualTo("DELETED");
                assertThat(count("qa_attachment_image")).isZero();
                assertThat(storage.size()).isEqualTo(1);
            } finally {
                releasePut.countDown();
                releaseDelete.countDown();
            }
        }
    }

    @Test
    void cleanupBeforePutCompletesReclaimsLateProviderBytes() throws Exception {
        QaPorts.AttachmentRef document = prepareDocumentWithImage();
        CountDownLatch putEntered = new CountDownLatch(1);
        CountDownLatch releasePut = new CountDownLatch(1);
        storage.beforeDerivedPut = () -> waitAt(putEntered, releasePut);
        Instant due = NOW.plus(QaAttachmentCleanup.DERIVED_CLEANUP_DELAY);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<?> publisher = pool.submit(() -> extractDocument(document));
            try {
                assertThat(putEntered.await(5, TimeUnit.SECONDS)).isTrue();
                UUID derived = stagedObjectWithIntent(due);
                cleanup.processObjectCleanup(derived, due);
                assertThat(objectState(derived)).isEqualTo("DELETED");
                assertThat(storage.size()).isEqualTo(1);
                releasePut.countDown();
                assertThatThrownBy(() -> publisher.get(5, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(QaAttachmentFailure.class);
                assertThat(objectState(derived)).isEqualTo("DELETED");
                assertThat(count("qa_attachment_image")).isZero();
                assertThat(storage.size()).isEqualTo(1);
                assertThat(jdbc.queryForObject("SELECT derived_put_pending FROM qa_attachment_object WHERE id = ?",
                        Boolean.class, derived)).isFalse();
            } finally {
                releasePut.countDown();
            }
        }
    }

    @Test
    void delayedCleanupPreservesPublishedManifestAndProviderBytes() throws Exception {
        QaPorts.AttachmentRef document = prepareDocumentWithImage();
        CountDownLatch putEntered = new CountDownLatch(1);
        CountDownLatch releasePut = new CountDownLatch(1);
        storage.afterDerivedPut = () -> waitAt(putEntered, releasePut);
        Instant due = NOW.plus(QaAttachmentCleanup.DERIVED_CLEANUP_DELAY);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<QaMediaPort.PreparedMedia> publisher = pool.submit(() -> extractDocument(document));
            try {
                assertThat(putEntered.await(5, TimeUnit.SECONDS)).isTrue();
                UUID derived = stagedObjectWithIntent(due);
                Future<?> cleaner = pool.submit(() -> {
                    publisher.get(5, TimeUnit.SECONDS);
                    cleanup.processObjectCleanup(derived, due);
                    return null;
                });
                releasePut.countDown();
                cleaner.get(5, TimeUnit.SECONDS);
                assertThat(objectState(derived)).isEqualTo("CONFIRMED");
                assertThat(count("qa_attachment_image")).isEqualTo(1);
                assertThat(extractDocument(document).images()).singleElement().satisfies(image ->
                        assertThat(image.content()).containsExactly(IMAGE));
                assertThat(storage.size()).isEqualTo(2);
            } finally {
                releasePut.countDown();
            }
        }
    }

    @Test
    void stageRollsBackWhenCleanupIntentCannotBeRegistered() throws Exception {
        QaPorts.AttachmentRef document = prepareDocumentWithImage();
        jdbc.update("UPDATE async_runtime_state SET gate_state = 'FENCED'");

        assertThatThrownBy(() -> extractDocument(document)).isInstanceOf(QaAttachmentFailure.class);

        assertThat(count("qa_attachment_object")).isEqualTo(1);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM async_outbox WHERE payload_ref LIKE 'object:%'
                """, Integer.class)).isZero();
        assertThat(storage.size()).isEqualTo(1);
    }

    @Test
    void recoveryReclaimsAWriteArrivingAfterTheWriterWasLost() {
        UUID derived = UUID.randomUUID();
        String key = storage.allocateDerivedKey(derived);
        jdbc.update("""
                INSERT INTO qa_attachment_object
                    (id, immutable_key, media_type, object_state, created_at, derived_execution_epoch, derived_put_pending)
                VALUES (?, ?, 'image/png', 'STAGED', ?, ?, TRUE)
                """, derived, key, Timestamp.from(NOW.minusSeconds(3600)), UUID.randomUUID());

        cleanup.processObjectCleanup(derived, NOW);
        assertThat(objectState(derived)).isEqualTo("DELETED");
        storage.putKey(key, "image/png", IMAGE);
        QaAttachmentOrphanCleanup recovery = context.getBean(QaAttachmentOrphanCleanup.class);
        assertThat(recovery.candidates(NOW, 10)).doesNotContain(derived);
        Instant retry = NOW.plus(QaAttachmentCleanup.UNCERTAIN_PUT_RECHECK);
        assertThat(recovery.candidates(retry, 10)).containsExactly(derived);
        cleanup.processObjectCleanup(derived, retry);
        assertThat(objectState(derived)).isEqualTo("DELETED");
        assertThat(storage.size()).isZero();
        assertThat(recovery.candidates(retry, 10)).isEmpty();
    }

    private QaDependencyAccess attachmentDependencyAccess() {
        var content = mock(QaPorts.ContentReader.class);
        when(content.sentVersionIds(List.of())).thenCallRealMethod();
        when(content.historySources(SESSION, List.of())).thenCallRealMethod();
        return new QaDependencyAccess(content, mock(MaterialSourcePorts.class),
                context.getBean(QaAttachmentRepository.class), context.getBean(QaAttachmentObjectRepository.class),
                context.getBean(QaAttachmentLifecycle.class), clock, mock(CoursePorts.HistoryAccess.class));
    }

    private QaPorts.AttachmentRef prepareDocumentWithImage() throws Exception {
        byte[] pdf = "%PDF-1.4\n1 0 obj<</Type /Page /Parent 2 0 R>>endobj\n%%EOF\n"
                .getBytes(StandardCharsets.UTF_8);
        QaAttachmentService.UploadTicket ticket = begin("race.pdf", "application/pdf", pdf);
        storage.put("application/pdf", pdf);
        QaViews.AttachmentView view = service.confirmUpload(ACTOR, SESSION, ticket.uploadId());
        imageExtractor = (fileName, mediaType, bytes) -> new ContentImageExtractor.Result(List.of(
                new ContentImageExtractor.ExtractedImage("PAGE", "p=1", 1, "image/png", IMAGE, sha256(IMAGE))));
        when(textExtractor.extract("race.pdf", "application/pdf", pdf)).thenReturn(
                new ContentTextExtractor.Result("test-text", "1", List.of()));
        return new QaPorts.AttachmentRef(view.attachmentId(), view.filename(), view.mediaType(),
                view.sizeBytes(), view.expiresAt(), true, UUID.randomUUID());
    }

    private QaMediaPort.PreparedMedia extractDocument(QaPorts.AttachmentRef document) {
        return extraction.prepareMedia(ACTOR, SESSION, List.of(document),
                new QaMediaPort.MediaBudget(4, 1024 * 1024, 4 * 1024 * 1024));
    }

    private UUID stagedObjectWithIntent(Instant due) {
        UUID derived = jdbc.queryForObject("SELECT id FROM qa_attachment_object WHERE object_state = 'STAGED'",
                UUID.class);
        assertThat(jdbc.queryForObject("""
                SELECT available_at FROM async_outbox WHERE payload_ref = ?
                """, Timestamp.class, "object:" + derived)).isEqualTo(Timestamp.from(due));
        return derived;
    }

    private String objectState(UUID objectId) {
        return jdbc.queryForObject("SELECT object_state FROM qa_attachment_object WHERE id = ?",
                String.class, objectId);
    }

    private static void waitAt(CountDownLatch entered, CountDownLatch release) {
        entered.countDown();
        try {
            if (!release.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out at the provider boundary.");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted at the provider boundary.", interrupted);
        }
    }

    private QaAttachmentService.UploadTicket begin(String filename, String mediaType, byte[] content) {
        return service.beginUpload(ACTOR, SESSION, request(UUID.randomUUID(), filename, mediaType, content));
    }

    private static QaAttachmentService.BeginUpload request(UUID requestId, String filename, String mediaType,
            byte[] content) {
        return new QaAttachmentService.BeginUpload(requestId, filename, new QaAttachmentService.FileSpec(mediaType, content.length, "SHA-256", sha256(content)));
    }

    private int count(String table) {
        Integer value = jdbc.queryForObject("SELECT count(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }

    private UUID objectId(UUID attachmentId) {
        return jdbc.queryForObject("SELECT object_id FROM qa_attachment WHERE id = ?", UUID.class, attachmentId);
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.qa", "io.github.iy88.project2.postgresql"})
    static class JpaConfiguration {
    }

    private static final class InMemoryStorage implements QaAttachmentStorage {
        private final Map<String, Stored> objects = new java.util.concurrent.ConcurrentHashMap<>();
        private final AtomicReference<Runnable> beforeNextDelete = new AtomicReference<>();
        private volatile Runnable beforeDerivedPut = () -> { };
        private volatile Runnable afterDerivedPut = () -> { };
        private String lastKey;
        private Instant reportedExpiry = OSS_EXPIRY;
        private boolean failProbe;

        void put(String mediaType, byte[] content) {
            if (lastKey == null) {
                throw new IllegalStateException("No upload was signed.");
            }
            objects.put(lastKey, new Stored(mediaType, content.clone(), NOW));
        }

        void putKey(String objectKey, String mediaType, byte[] content) {
            objects.put(objectKey, new Stored(mediaType, content.clone(), NOW));
        }

        void putAt(String objectKey, String mediaType, byte[] content, Instant writeTime) {
            objects.put(objectKey, new Stored(mediaType, content.clone(), writeTime));
        }

        int size() {
            return objects.size();
        }

        @Override
        public String allocateKey(UUID objectId) {
            return "qa/attachment/original/" + objectId;
        }

        @Override
        public String allocateDerivedKey(UUID objectId) {
            return "qa/attachment/derived/" + objectId;
        }

        @Override
        public void put(String objectKey, String mediaType, byte[] content) {
            beforeDerivedPut.run();
            objects.put(objectKey, new Stored(mediaType, content.clone(), NOW));
            afterDerivedPut.run();
        }

        @Override
        public SignedUpload signPut(String objectKey, String mediaType, long sizeBytes, Instant expiresAt) {
            lastKey = objectKey;
            return new SignedUpload("https://oss.example.test/upload/" + objectKey, Map.of("Content-Type", mediaType));
        }

        @Override
        public String signGet(String objectKey, Instant expiresAt) {
            return "https://signed.example.test/" + objectKey;
        }

        @Override
        public Optional<ObjectStat> stat(String objectKey) {
            Stored stored = objects.get(objectKey);
            if (stored == null) {
                return Optional.empty();
            }
            byte[] header = java.util.Arrays.copyOf(stored.content(), Math.min(64, stored.content().length));
            return Optional.of(new ObjectStat(stored.content().length, stored.mediaType(), sha256(stored.content()), header, stored.lastModified(), stored.content(), reportedExpiry));
        }

        @Override
        public Optional<ObjectMeta> probe(String objectKey) throws IOException {
            if (failProbe) {
                throw new IOException("OSS temporarily unavailable.");
            }
            Stored stored = objects.get(objectKey);
            if (stored == null) {
                return Optional.empty();
            }
            return Optional.of(new ObjectMeta(stored.content().length, stored.mediaType(), stored.lastModified(), reportedExpiry));
        }

        @Override
        public Optional<ObjectStat> inspect(String objectKey, long maxBytes) throws IOException {
            if (maxBytes < 1) {
                throw new IOException("QA attachment inspection bound is invalid.");
            }
            Optional<ObjectStat> found = stat(objectKey);
            if (found.isEmpty()) {
                return found;
            }
            ObjectStat stat = found.get();
            if (stat.sizeBytes() > maxBytes || stat.content().length == stat.sizeBytes()) {
                return found;
            }
            Optional<byte[]> bytes = read(objectKey, stat.sizeBytes());
            if (bytes.isEmpty()) {
                return Optional.empty();
            }
            return Optional.of(new ObjectStat(stat.sizeBytes(), stat.contentType(), stat.checksum(), stat.header(), stat.lastModified(), bytes.get(), stat.expiresAt()));
        }

        @Override
        public Optional<byte[]> read(String objectKey, long sizeBytes) {
            Stored stored = objects.get(objectKey);
            return stored == null ? Optional.empty() : Optional.of(stored.content().clone());
        }

        @Override
        public void delete(String objectKey) {
            Optional.ofNullable(beforeNextDelete.getAndSet(null)).ifPresent(Runnable::run);
            objects.remove(objectKey);
        }

        private record Stored(String mediaType, byte[] content, Instant lastModified) { }
    }

    private record AdminSettings(String url, String username, String password) {
        static AdminSettings load(Path file) throws IOException {
            Properties properties = new Properties();
            try (var reader = Files.newBufferedReader(file)) {
                properties.load(reader);
            }
            if (!"dev".equals(properties.getProperty("APP_ENV"))) {
                throw new IllegalArgumentException("The PostgreSQL integration file must set APP_ENV=dev");
            }
            return new AdminSettings(required(properties, "DATABASE_URL"), required(properties, "DATABASE_USERNAME"), required(properties, "DATABASE_PASSWORD"));
        }

        String database() {
            return url.substring(url.lastIndexOf('/') + 1);
        }

        PGSimpleDataSource source(String targetDatabase) {
            int slash = url.lastIndexOf('/');
            PGSimpleDataSource source = new PGSimpleDataSource();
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
