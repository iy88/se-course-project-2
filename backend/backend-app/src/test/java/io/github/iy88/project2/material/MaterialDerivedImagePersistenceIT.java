package io.github.iy88.project2.material;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.contracts.course.CoursePorts;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationAvailability;
import io.github.iy88.project2.contracts.course.MaterialSourcePorts.CitationSource;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.material.access.MaterialAccess;
import io.github.iy88.project2.material.access.MaterialSourcePortsAdapter;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionBlockRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionImageRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractionLimits;
import io.github.iy88.project2.material.extraction.MaterialExtractionRepository;
import io.github.iy88.project2.material.extraction.MaterialExtractions;
import io.github.iy88.project2.material.extraction.MaterialImageExtractor;
import io.github.iy88.project2.material.extraction.MaterialTextExtractor;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialCleanupRecovery;
import io.github.iy88.project2.material.upload.MaterialCleanups;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialRepository;
import io.github.iy88.project2.material.version.MaterialVersionRepository;
import io.github.iy88.project2.postgresql.JpaOutboxStore;
import io.github.iy88.project2.postgresql.JpaRuntimeStateStore;
import io.github.iy88.project2.postgresql.PostgresOutboxNotification;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Proves derived material image PUT/cleanup boundaries against real PostgreSQL transactions. */
@EnabledIfSystemProperty(named = "it.dbInitEnvFile", matches = ".+")
class MaterialDerivedImagePersistenceIT {
    private static final UUID ACTOR = UUID.fromString("00000000-0000-4000-8000-0000000000c1");
    // Match PostgreSQL timestamptz precision for exact lease-boundary comparisons after reload.
    private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.MICROS);
    private static final Instant CLEANUP_DUE = NOW.plus(Duration.ofHours(1));
    private static final byte[] PDF = "pdf-with-two-images".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    private String database;
    private JdbcTemplate adminJdbc;
    private JdbcTemplate jdbc;
    private AnnotationConfigApplicationContext context;
    private FakeStorage storage;
    private Runnable beforeParse;
    private MaterialImageExtractor imageExtractor;
    private UUID recoveryEpoch;
    private MaterialExtractions extractions;
    private MaterialSourcePortsAdapter adapter;
    private CoursePorts courses;
    private TransactionTemplate outerTx;
    private UUID materialId;
    private UUID versionId;
    private UUID fileId;

    @BeforeEach
    void setUp() throws Exception {
        Properties props = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(System.getProperty("it.dbInitEnvFile")))) {
            props.load(reader);
        }
        String adminUrl = props.getProperty("DATABASE_URL");
        database = "material_derived_it_" + UUID.randomUUID().toString().replace("-", "");
        PGSimpleDataSource adminSource = source(adminUrl, props.getProperty("DATABASE_USERNAME"),
                props.getProperty("DATABASE_PASSWORD"));
        adminJdbc = new JdbcTemplate(adminSource);
        adminJdbc.execute("CREATE DATABASE " + database);
        PGSimpleDataSource appSource = source(
                adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database,
                props.getProperty("DATABASE_USERNAME"), props.getProperty("DATABASE_PASSWORD"));
        Flyway.configure().dataSource(appSource).defaultSchema("public").load().migrate();
        jdbc = new JdbcTemplate(appSource);
        recoveryEpoch = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.async_runtime_state
                    (singleton, gate_state, recovery_epoch, topology_version)
                VALUES (true, 'OPEN', ?, 'derived-it')
                ON CONFLICT (singleton) DO UPDATE SET gate_state = 'OPEN', recovery_epoch = EXCLUDED.recovery_epoch
                """, recoveryEpoch);

        storage = new FakeStorage();
        materialId = UUID.randomUUID();
        versionId = UUID.randomUUID();
        fileId = UUID.randomUUID();
        seedSource();

        imageExtractor = mock(MaterialImageExtractor.class);
        List<MaterialImageExtractor.ExtractedImage> images = List.of(
                image("first.png", "p=1", 1),
                image("second.png", "p=1", 2));
        when(imageExtractor.extract(any(), any(), any()))
                .thenReturn(new MaterialImageExtractor.Result(images));
        beforeParse = () -> { };
        MaterialTextExtractor textExtractor = (name, type, bytes) -> {
            beforeParse.run();
            return new MaterialTextExtractor.Result("test-text", "1",
                    List.of(new MaterialTextExtractor.Unit("PAGE", "p=1", "page one text")));
        };

        context = new AnnotationConfigApplicationContext();
        context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("derived-it", Map.of(
                "spring.flyway.enabled", "false",
                "spring.jpa.hibernate.ddl-auto", "none",
                "spring.jpa.open-in-view", "false",
                "spring.jpa.database-platform", "org.hibernate.dialect.PostgreSQLDialect",
                "spring.jpa.properties.hibernate.boot.allow_jdbc_metadata_access", "false")));
        context.registerBean(PGSimpleDataSource.class, () -> appSource);
        context.registerBean(Clock.class, () -> Clock.fixed(NOW, ZoneOffset.UTC));
        context.registerBean(MaterialObjectStorage.class, () -> storage);
        context.registerBean(MaterialImageExtractor.class, () -> imageExtractor);
        context.registerBean(MaterialTextExtractor.class, () -> textExtractor);
        context.registerBean(MaterialExtractionLimits.class,
                () -> new MaterialExtractionLimits(32 * 1024 * 1024, 64 * 1024 * 1024,
                        List.of(Duration.ofSeconds(5), Duration.ofSeconds(30))));
        courses = mock(CoursePorts.class);
        when(courses.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(),
                List.of(new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()),
                        materialId)), List.of(), List.of()));
        context.registerBean(CoursePorts.class, () -> courses);
        context.registerBean(MaterialAccess.class, () -> mock(MaterialAccess.class));
        context.register(JpaConfig.class, MaterialExtractionRepository.class,
                MaterialExtractionBlockRepository.class, MaterialExtractionImageRepository.class,
                MaterialExtractionBlockImageRepository.class, MaterialFileRepository.class,
                MaterialVersionRepository.class, MaterialRepository.class, MaterialObjectRepository.class,
                JpaRuntimeStateStore.class, PostgresOutboxNotification.class, JpaOutboxStore.class,
                MaterialTasks.class, MaterialCleanups.class, MaterialCleanupRecovery.class, MaterialExtractions.class,
                MaterialSourcePortsAdapter.class);
        context.refresh();
        extractions = context.getBean(MaterialExtractions.class);
        adapter = context.getBean(MaterialSourcePortsAdapter.class);
        outerTx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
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
    void publishCommitsConfirmedDerivedObjectsAndReadyTogetherAndKeepsBytesSafe() {
        outerTx.executeWithoutResult(status -> extractions.run(versionId, 0, recoveryEpoch, NOW));

        assertThat(storage.putTxActive()).containsExactly(false, false);
        assertThat(jdbc.queryForObject("SELECT extraction_status FROM material_extraction WHERE attempt = 0",
                String.class)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM material_object WHERE object_status = 'CONFIRMED' AND id <> ?
                """, Integer.class, originalObjectId())).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_image WHERE kind = 'DERIVED'",
                Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_block_image", Integer.class))
                .isEqualTo(2);

        List<UUID> derivedIds = jdbc.queryForList(
                "SELECT derived_object_id FROM material_extraction_image WHERE kind = 'DERIVED'", UUID.class);
        assertThat(publishDueCleanupIntents(CLEANUP_DUE)).extracting(MessageEnvelope::sourceId)
                .containsExactlyInAnyOrderElementsOf(derivedIds);
        MaterialCleanups cleanups = context.getBean(MaterialCleanups.class);
        MaterialCleanupRecovery recovery = context.getBean(MaterialCleanupRecovery.class);
        for (UUID id : derivedIds) {
            assertThat(cleanups.claim(id, storage.allocateKey(id), CLEANUP_DUE)).isEmpty();
            assertThat(recovery.recover(id, CLEANUP_DUE.plus(Duration.ofDays(1)))).isFalse();
        }
        assertThat(recovery.candidates(CLEANUP_DUE.plus(Duration.ofDays(1)), 10)).isEmpty();
        assertThat(publishDueCleanupIntents(CLEANUP_DUE.plus(Duration.ofDays(1)))).isEmpty();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM material_object WHERE staged_extraction_id IS NOT NULL
                    AND (derived_put_pending OR delete_retry_at IS NOT NULL)
                """, Integer.class)).isZero();
        assertThat(storage.deleteTxActive).isEmpty();
        assertThat(storage.bytesStored()).isEqualTo(3);
    }

    @Test
    void extractionCommitsIndependentlyOfTheDeliveryTransaction() {
        assertThatThrownBy(() -> outerTx.execute(status -> {
            extractions.run(versionId, 0, recoveryEpoch, NOW);
            throw new IllegalStateException("simulate an acknowledgement failure");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.queryForObject("SELECT extraction_status FROM material_extraction WHERE attempt = 0",
                String.class)).isEqualTo("READY");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_image", Integer.class)).isEqualTo(2);
        assertThat(storage.putTxActive()).containsExactly(false, false);
        assertThat(storage.bytesStored()).isEqualTo(3);
    }

    @Test
    void citationAvailabilityUsesTheExactCurrentPublicFileWithoutRecordingAnOpen() {
        jdbc.update("""
                UPDATE public.material_version SET version_status = 'AVAILABLE', index_input_digest = 'digest',
                    effective_at = ? WHERE id = ?
                """, Timestamp.from(NOW), versionId);
        var current = new CitationSource(materialId, versionId, fileId);
        var wrongFile = new CitationSource(materialId, versionId, UUID.randomUUID());
        var wrongMaterial = new CitationSource(UUID.randomUUID(), versionId, fileId);
        var absentVersion = new CitationSource(materialId, UUID.randomUUID(), fileId);
        when(courses.publiclyBoundMaterials(Set.of(materialId))).thenReturn(Set.of(materialId));

        assertThat(adapter.citationFileNames(List.of(current, wrongFile, wrongMaterial, absentVersion)))
                .containsExactlyEntriesOf(Map.of(current, "derived.pdf"));
        assertThat(adapter.citationAvailability(List.of(current, wrongFile, wrongMaterial, absentVersion)))
                .containsEntry(current, CitationAvailability.AVAILABLE)
                .containsEntry(wrongFile, CitationAvailability.UNAVAILABLE)
                .containsEntry(wrongMaterial, CitationAvailability.UNAVAILABLE)
                .containsEntry(absentVersion, CitationAvailability.UNAVAILABLE);

        when(courses.publiclyBoundMaterials(Set.of(materialId))).thenReturn(Set.of());
        assertThat(adapter.citationAvailability(List.of(current))).containsEntry(current, CitationAvailability.UNAVAILABLE);
        when(courses.publiclyBoundMaterials(Set.of(materialId))).thenReturn(Set.of(materialId));
        jdbc.update("UPDATE public.material_version SET version_status = 'SUPERSEDED' WHERE id = ?", versionId);
        assertThat(adapter.citationAvailability(List.of(current))).containsEntry(current, CitationAvailability.UNAVAILABLE);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.material_open_fact", Integer.class)).isZero();
    }

    @Test
    void availableVersionExposesFrozenFileBlocksAndImagesThroughTheSourceAdapter() throws Exception {
        outerTx.executeWithoutResult(status -> extractions.run(versionId, 0, recoveryEpoch, NOW));
        jdbc.update("""
                UPDATE public.material_version
                SET version_status = 'AVAILABLE', index_input_digest = 'digest', effective_at = ?,
                    file_set_fingerprint = ?
                WHERE id = ?
                """, Timestamp.from(NOW), MaterialExtractions.fingerprint(fileId, originalObjectId()),
                versionId);
        when(courses.activeProjection(any(), any())).thenReturn(new CoursePorts.ActiveProjection(List.of(),
                List.of(new CoursePorts.Binding(UUID.randomUUID(),
                        new CoursePorts.SectionContext(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID()),
                        materialId)), List.of(), List.of()));

        when(courses.publiclyBoundMaterials(Set.of(materialId))).thenReturn(Set.of(materialId));
        var frozen = adapter.readActiveBlocks(versionId);

        assertThat(frozen.extractionAttempt()).isEqualTo(0);
        assertThat(frozen.fileId()).isEqualTo(fileId);
        assertThat(frozen.blocks()).singleElement().satisfies(block -> {
            assertThat(block.fileId()).isEqualTo(fileId);
            assertThat(block.objectId()).isEqualTo(originalObjectId());
            assertThat(block.ordinal()).isEqualTo(1);
            assertThat(block.unitRef()).isEqualTo("p=1");
            assertThat(block.imageRefs()).hasSize(2).allSatisfy(image -> {
                assertThat(image.unitRef()).isEqualTo("p=1");
                assertThat(image.objectId()).isNotEqualTo(originalObjectId());
            });
        });
        var evidence = adapter.evidenceImages(versionId, fileId, "p=1");
        assertThat(evidence).hasSize(2).allSatisfy(image -> {
            assertThat(image.materialVersionId()).isEqualTo(versionId);
            assertThat(image.materialFileId()).isEqualTo(fileId);
            assertThat(image.objectId()).isNotEqualTo(originalObjectId());
        });
        var first = evidence.getFirst();
        assertThat(adapter.readImage(versionId, fileId, first.objectId(), first.sizeBytes()))
                .isPresent();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM material_extraction_image WHERE attempt = 0 AND file_id = ?
                """, Integer.class, fileId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM material_extraction_block_image WHERE attempt = 0 AND file_id = ?
                """, Integer.class, fileId)).isEqualTo(2);
    }

    @Test
    void secondDerivedPutFailureLeavesNoBlocksOrManifestAndKeepsOrphanCleanup() {
        storage.failPutOn = 2;

        outerTx.executeWithoutResult(status -> extractions.run(versionId, 0, recoveryEpoch, NOW));

        assertThat(jdbc.queryForObject("""
                SELECT extraction_status FROM material_extraction WHERE attempt = 0
                """, String.class)).isNotEqualTo("READY");
        assertThat(jdbc.queryForObject("""
                SELECT extraction_status FROM material_extraction WHERE attempt = 1
                """, String.class)).isEqualTo("WAITING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_block", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_image", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM material_object WHERE object_status = 'STAGED'
                """, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM async_outbox WHERE routing_key = 'material.cleanup'
                """, Integer.class)).isEqualTo(2);
        assertThat(storage.bytesStored()).isEqualTo(1);
    }

    @Test
    void staleExtractionEpochCannotReplaceTheCurrentAttemptOrWriteBlocks() {
        jdbc.update("""
                INSERT INTO public.material_extraction
                (id, material_version_id, material_id, source_file_set_fingerprint, attempt,
                 extraction_status, next_attempt_at, created_at)
                VALUES (?, ?, ?, ?, 1, 'WAITING', ?, ?)
                """, UUID.randomUUID(), versionId, materialId, MaterialExtractions.fingerprint(fileId,
                originalObjectId()), Timestamp.from(NOW), Timestamp.from(NOW));

        outerTx.executeWithoutResult(status -> extractions.run(versionId, 0, recoveryEpoch, NOW));

        assertThat(jdbc.queryForObject("""
                SELECT extraction_status FROM material_extraction WHERE attempt = 0
                """, String.class)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("""
                SELECT failure_reason FROM material_extraction WHERE attempt = 0
                """, String.class)).contains("superseded");
        assertThat(jdbc.queryForObject("""
                SELECT extraction_status FROM material_extraction WHERE attempt = 1
                """, String.class)).isEqualTo("WAITING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_block", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_object WHERE id <> ?", Integer.class,
                originalObjectId())).isZero();
        assertThat(storage.bytesStored()).isEqualTo(1);
    }

    @Test
    void replacementDeletesManifestAndSchedulesCleanupOfConfirmedDerivedObjects() {
        outerTx.executeWithoutResult(status -> extractions.run(versionId, 0, recoveryEpoch, NOW));
        assertThat(storage.bytesStored()).isEqualTo(3);

        outerTx.executeWithoutResult(status -> extractions.discardForReplacement(versionId));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_block", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_image", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_block_image", Integer.class))
                .isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM material_object WHERE object_status = 'CLEANUP_PENDING'
                """, Integer.class)).isEqualTo(2);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM async_outbox WHERE routing_key = 'material.cleanup'
                """, Integer.class)).isEqualTo(4);
        assertThat(storage.bytesStored()).isEqualTo(3);
    }

    @Test
    void cleanupAfterLeaseExpiryFencesPublicationAndTracksAnUncertainPut() throws Exception {
        MaterialCleanups cleanups = context.getBean(MaterialCleanups.class);
        CountDownLatch putEntered = new CountDownLatch(1);
        CountDownLatch finishPut = new CountDownLatch(1);
        var writingKey = new AtomicReference<String>();
        storage.beforePut = key -> {
            writingKey.compareAndSet(null, key);
            putEntered.countDown();
            await(finishPut);
        };
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var writer = workers.submit(() -> extractions.run(versionId, 0, recoveryEpoch, NOW));
            try {
                await(putEntered);
                String objectKey = writingKey.get();
                UUID objectId = jdbc.queryForObject("SELECT id FROM material_object WHERE object_key = ?",
                        UUID.class, objectKey);
                assertThat(cleanups.claim(objectId, objectKey, NOW)).isEmpty();
                var claimed = workers.submit(() -> cleanups.claim(objectId, objectKey, CLEANUP_DUE))
                        .get(10, TimeUnit.SECONDS).orElseThrow();
                assertThat(claimed.waitingForWriter()).isFalse();
                assertThat(claimed.derivedPutPending()).isTrue();
                assertThat(storage.values).doesNotContainKey(objectKey);
                assertThat(jdbc.queryForObject("SELECT object_status FROM material_object WHERE id = ?",
                        String.class, objectId)).isEqualTo("CLEANUP_CLAIMED");
            } finally {
                finishPut.countDown();
            }
            writer.get(10, TimeUnit.SECONDS);
        }

        assertThat(jdbc.queryForObject("SELECT extraction_status FROM material_extraction WHERE attempt = 0",
                String.class)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_image", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_block", Integer.class)).isZero();
        assertThat(storage.values.get(writingKey.get()))
                .containsExactly(image("first.png", "p=1", 1).content());

        deleteUnpublishedImages();

        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_object WHERE object_status = 'DELETED'",
                Integer.class)).isEqualTo(2);
        assertThat(storage.values).containsOnlyKeys(storage.originalKey);
        assertThat(storage.values.get(storage.originalKey)).containsExactly(PDF);
        assertThat(storage.deleteTxActive).containsExactly(false, false);
    }

    @Test
    void recoversBytesThatArriveAfterCleanupFollowingWorkerExit() {
        var writingKey = new AtomicReference<String>();
        storage.beforePut = key -> {
            writingKey.set(key);
            // The provider accepted a request whose result this worker never learned.
            throw new SimulatedWorkerExit();
        };

        assertThatThrownBy(() -> extractions.run(versionId, 0, recoveryEpoch, NOW)).isInstanceOf(SimulatedWorkerExit.class);

        String key = writingKey.get();
        UUID objectId = jdbc.queryForObject("SELECT id FROM material_object WHERE object_key = ?", UUID.class, key);
        assertThat(objectId).isNotNull();
        assertThat(jdbc.queryForObject("SELECT derived_put_pending FROM material_object WHERE id = ?",
                Boolean.class, objectId)).isTrue();
        assertThat(jdbc.queryForObject("SELECT extraction_status FROM material_extraction WHERE attempt = 0",
                String.class)).isEqualTo("RUNNING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_image", Integer.class)).isZero();
        assertThat(storage.values).containsOnlyKeys(storage.originalKey);
        var originalIntents = publishDueCleanupIntents(CLEANUP_DUE);
        assertThat(originalIntents).extracting(MessageEnvelope::sourceId)
                .containsExactlyInAnyOrderElementsOf(derivedObjectIds());
        assertThat(originalIntents).hasSize(2);

        deleteUnpublishedImages();

        assertThat(objectStatus(objectId)).isEqualTo("DELETED");
        assertThat(storage.values).doesNotContainKey(key);
        Instant retryAt = jdbc.queryForObject("SELECT delete_retry_at FROM material_object WHERE id = ?",
                Timestamp.class, objectId).toInstant();
        assertThat(retryAt).isAfter(CLEANUP_DUE);
        // The storage server finishes the original in-flight PUT after the successful DELETE.
        byte[] lateBytes = image("first.png", "p=1", 1).content();
        storage.values.put(key, lateBytes.clone());
        assertThat(storage.values.get(key)).containsExactly(lateBytes);

        var cleanups = context.getBean(MaterialCleanups.class);
        var recovery = context.getBean(MaterialCleanupRecovery.class);
        assertThat(cleanups.claim(objectId, key, retryAt.minusMillis(1))).isEmpty();
        assertThat(recovery.candidates(retryAt.minusMillis(1), 10)).isEmpty();
        assertThat(recovery.candidates(retryAt, 10)).containsExactly(objectId);
        assertThat(recovery.recover(objectId, retryAt)).isTrue();
        assertThat(recovery.recover(objectId, retryAt)).isFalse();
        assertThat(publishDueCleanupIntents(retryAt)).singleElement().satisfies(retry -> {
            assertThat(retry.sourceId()).isEqualTo(objectId);
            assertThat(retry.dispatchNo()).isEqualTo(2);
        });

        var lateDelete = cleanups.claim(objectId, key, retryAt).orElseThrow();
        assertThat(lateDelete.waitingForWriter()).isFalse();
        delete(cleanups, lateDelete);
        assertThat(cleanups.markDeleted(lateDelete, retryAt)).isTrue();

        assertThat(objectStatus(objectId)).isEqualTo("DELETED");
        assertThat(recovery.candidates(retryAt, 10)).isEmpty();
        assertThat(storage.values).containsOnlyKeys(storage.originalKey);
        assertThat(storage.values.get(storage.originalKey)).containsExactly(PDF);
        assertThat(storage.deleteTxActive).containsExactly(false, false, false);
    }

    @Test
    void recoveryTakesAnExpiredClaimWhileTheOldParserIsStillRunning() throws Exception {
        CountDownLatch parsing = new CountDownLatch(1);
        CountDownLatch finishParse = new CountDownLatch(1);
        beforeParse = () -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            parsing.countDown();
            await(finishParse);
        };
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var old = workers.submit(() -> extractions.run(versionId, 0, recoveryEpoch, NOW));
            try {
                await(parsing);
                assertThat(jdbc.queryForObject("SELECT extraction_status FROM material_extraction WHERE attempt = 0",
                        String.class)).isEqualTo("RUNNING");
                Duration timeout = Duration.ofSeconds(120);
                Instant expiry = NOW.plus(timeout);
                assertThat(extractions.recoverExpiredClaim(versionId, 0, expiry.minus(1, ChronoUnit.MICROS),
                        timeout)).isFalse();
                assertThat(extractions.recoverExpiredClaim(versionId, 0, expiry, timeout)).isTrue();
            } finally {
                finishParse.countDown();
            }
            old.get(10, TimeUnit.SECONDS);
        }

        assertThat(jdbc.queryForList("SELECT extraction_status FROM material_extraction ORDER BY attempt",
                String.class)).containsExactly("FAILED", "WAITING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_block", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_image", Integer.class)).isZero();
        assertThat(storage.values).containsOnlyKeys(storage.originalKey);
    }

    @Test
    void recoveryEpochChangeFencesLateParserAndAllowsTheNewAttemptToPublish() throws Exception {
        UUID newEpoch = UUID.randomUUID();
        extractions.run(versionId, 0, newEpoch, NOW);
        assertThat(attemptStatuses()).containsExactly("WAITING");
        changeRecoveryGate("FENCED", recoveryEpoch);
        extractions.run(versionId, 0, recoveryEpoch, NOW);
        assertThat(attemptStatuses()).containsExactly("WAITING");
        changeRecoveryGate("OPEN", recoveryEpoch);

        // With no derived images the late parser reaches the final transaction directly.
        when(imageExtractor.extract(any(), any(), any())).thenReturn(new MaterialImageExtractor.Result(List.of()));
        CountDownLatch parsing = new CountDownLatch(1);
        CountDownLatch finishParse = new CountDownLatch(1);
        beforeParse = () -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            parsing.countDown();
            await(finishParse);
        };
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var old = workers.submit(() -> extractions.run(versionId, 0, recoveryEpoch, NOW));
            try {
                await(parsing);
                assertThat(attemptStatuses()).containsExactly("RUNNING");
                assertThat(extractions.run(versionId, 0, recoveryEpoch, NOW)).isFalse();
                workers.submit(() -> changeRecoveryGate("OPEN", newEpoch)).get(10, TimeUnit.SECONDS);
            } finally {
                finishParse.countDown();
            }
            old.get(10, TimeUnit.SECONDS);
        }

        assertThat(attemptStatuses()).containsExactly("RUNNING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_block", Integer.class)).isZero();
        Instant expiry = NOW.plusSeconds(120);
        assertThat(extractions.recoverExpiredClaim(versionId, 0, expiry, Duration.ofSeconds(120))).isTrue();
        beforeParse = () -> { };
        extractions.run(versionId, 1, recoveryEpoch, expiry.plusSeconds(5));
        assertThat(attemptStatuses()).containsExactly("FAILED", "WAITING");
        assertThat(extractions.run(versionId, 1, newEpoch, expiry.plusSeconds(5))).isTrue();
        assertThat(attemptStatuses()).containsExactly("FAILED", "READY");
        assertThat(jdbc.queryForList("""
                SELECT e.attempt FROM material_extraction_block b JOIN material_extraction e ON e.id = b.extraction_id
                """, Integer.class)).containsExactly(1);
    }

    @Test
    void recoveryEpochChangeStopsAdditionalPutsAndLeavesTheFirstPutForCleanup() throws Exception {
        CountDownLatch writing = new CountDownLatch(1);
        CountDownLatch finishPut = new CountDownLatch(1);
        storage.beforePut = key -> {
            writing.countDown();
            await(finishPut);
        };
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var old = workers.submit(() -> extractions.run(versionId, 0, recoveryEpoch, NOW));
            try {
                await(writing);
                workers.submit(() -> changeRecoveryGate("OPEN", UUID.randomUUID())).get(10, TimeUnit.SECONDS);
            } finally {
                finishPut.countDown();
            }
            old.get(10, TimeUnit.SECONDS);
        }

        assertThat(storage.putCalls).isEqualTo(1);
        assertThat(storage.bytesStored()).isEqualTo(2);
        assertThat(attemptStatuses()).containsExactly("RUNNING");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM material_extraction_image", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM material_object WHERE object_status = 'STAGED' AND derived_put_pending
                """, Integer.class)).isEqualTo(1);
    }

    private List<String> attemptStatuses() {
        return jdbc.queryForList("SELECT extraction_status FROM material_extraction ORDER BY attempt", String.class);
    }

    private void changeRecoveryGate(String gate, UUID epoch) {
        jdbc.update("""
                UPDATE public.async_runtime_state SET gate_state = ?, recovery_epoch = ? WHERE singleton
                """, gate, epoch);
    }

    private List<UUID> derivedObjectIds() {
        return jdbc.queryForList("SELECT id FROM material_object WHERE staged_extraction_id IS NOT NULL ORDER BY id",
                UUID.class);
    }

    private void deleteUnpublishedImages() {
        MaterialCleanups cleanups = context.getBean(MaterialCleanups.class);
        for (UUID id : derivedObjectIds()) {
            var claimed = cleanups.claim(id, storage.allocateKey(id), CLEANUP_DUE).orElseThrow();
            // The service must suspend an existing transaction when it deletes bytes.
            outerTx.executeWithoutResult(status -> delete(cleanups, claimed));
            assertThat(cleanups.markDeleted(claimed, CLEANUP_DUE)).isTrue();
        }
    }

    private List<MessageEnvelope> publishDueCleanupIntents(Instant at) {
        var outbox = context.getBean(OutboxStore.class);
        UUID epoch = jdbc.queryForObject("SELECT recovery_epoch FROM public.async_runtime_state WHERE singleton",
                UUID.class);
        return outbox.due(epoch, MaterialTasks.CLEANUP_ROUTE, 10, at).stream().map(row -> {
            MessageEnvelope envelope = row.envelope();
            assertThat(outbox.recordConfirmed(envelope.messageId(), epoch, at)).isTrue();
            return envelope;
        }).toList();
    }

    private String objectStatus(UUID id) {
        return jdbc.queryForObject("SELECT object_status FROM material_object WHERE id = ?", String.class, id);
    }

    private static final class SimulatedWorkerExit extends Error {
        private static final long serialVersionUID = 1L;
    }

    private static void delete(MaterialCleanups cleanups, MaterialCleanups.Deletion deletion) {
        try {
            cleanups.delete(deletion);
        } catch (IOException failure) {
            throw new java.io.UncheckedIOException(failure);
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            if (!latch.await(10, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out waiting for the race participant");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private static MaterialImageExtractor.ExtractedImage image(String name, String locator, int ordinal) {
        byte[] bytes = ("png-" + name).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return new MaterialImageExtractor.ExtractedImage("PAGE", locator, ordinal, "image/png", bytes,
                MaterialExtractions.sha256(name));
    }

    private void seedSource() {
        UUID originalObject = UUID.randomUUID();
        String fingerprint = MaterialExtractions.fingerprint(fileId, originalObject);
        jdbc.update("""
                INSERT INTO public.material
                (id, name, current_maintainer_id, restrict_new_binding, created_by, created_at, row_version, source_revision)
                VALUES (?, 'Derived fixture', ?, false, ?, ?, 0, 0)
                """, materialId, ACTOR, ACTOR, Timestamp.from(NOW));
        jdbc.update("""
                INSERT INTO public.material_version
                (id, material_id, version_no, version_status, version_note, file_set_fingerprint,
                 created_by, created_at, row_version)
                VALUES (?, ?, 1, 'EDITING', 'v1', ?, ?, ?, 0)
                """, versionId, materialId, fingerprint, ACTOR, Timestamp.from(NOW));
        jdbc.update("""
                INSERT INTO public.material_object
                (id, object_key, object_status, media_type, size_bytes, checksum, checksum_algorithm, created_at)
                VALUES (?, 'material/original/derived-it', 'CONFIRMED', 'application/pdf', ?, ?, 'SHA-256', ?)
                """, originalObject, PDF.length, MaterialExtractions.sha256("pdf"), Timestamp.from(NOW));
        jdbc.update("""
                INSERT INTO public.material_file
                (id, version_id, upload_id, object_id, file_name, media_type, size_bytes, checksum,
                 upload_status, extraction_status, created_at)
                VALUES (?, ?, ?, ?, 'derived.pdf', 'application/pdf', ?, 'checksum', 'CONFIRMED', 'WAITING', ?)
                """, fileId, versionId, UUID.randomUUID(), originalObject, PDF.length, Timestamp.from(NOW));
        jdbc.update("""
                INSERT INTO public.material_extraction
                (id, material_version_id, material_id, source_file_set_fingerprint, attempt,
                 extraction_status, next_attempt_at, created_at)
                VALUES (?, ?, ?, ?, 0, 'WAITING', ?, ?)
                """, UUID.randomUUID(), versionId, materialId, fingerprint, Timestamp.from(NOW), Timestamp.from(NOW));
        storage.originalKey = "material/original/derived-it";
        storage.originalBytes = PDF.clone();
        storage.values.put("material/original/derived-it", PDF.clone());
    }

    private UUID originalObjectId() {
        return jdbc.queryForObject("SELECT object_id FROM material_file WHERE id = ?", UUID.class, fileId);
    }

    private static PGSimpleDataSource source(String url, String username, String password) {
        PGSimpleDataSource source = new PGSimpleDataSource();
        source.setUrl(url);
        source.setUser(username);
        source.setPassword(password);
        return source;
    }

    @TestConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    @EntityScan(basePackages = {"io.github.iy88.project2.material", "io.github.iy88.project2.postgresql"})
    static class JpaConfig {
    }

    private static final class FakeStorage implements MaterialObjectStorage {
        private final Map<String, byte[]> values = new ConcurrentHashMap<>();
        private final List<Boolean> putTxActive = new ArrayList<>();
        private final List<Boolean> deleteTxActive = new ArrayList<>();
        String originalKey;
        byte[] originalBytes;

        List<Boolean> putTxActive() {
            return List.copyOf(putTxActive);
        }

        int putCalls;
        int failPutOn = -1;
        Consumer<String> beforePut = key -> { };

        int bytesStored() {
            return values.size();
        }

        @Override
        public String allocateKey(UUID objectId) {
            return "material/derived/" + objectId;
        }

        @Override
        public SignedUpload signPut(String objectKey, String mediaType, long sizeBytes, Instant expiresAt) {
            return new SignedUpload("https://example.test/put", Map.of());
        }

        @Override
        public String signDownload(String objectKey, String fileName, Instant expiresAt) {
            return signGet(objectKey, expiresAt);
        }

        @Override
        public String signGet(String objectKey, Instant expiresAt) {
            return "https://example.test/get";
        }

        @Override
        public ObjectStat stat(String objectKey) {
            byte[] value = values.get(objectKey);
            return new ObjectStat(value == null ? 0 : value.length, "image/png", "hash");
        }

        @Override
        public void read(String objectKey, long confirmedSize, Consumer<byte[]> consumer) throws IOException {
            byte[] value = values.get(objectKey);
            if (value == null) {
                throw new IOException("missing");
            }
            consumer.accept(value);
        }

        @Override
        public void put(String objectKey, String mediaType, byte[] content) {
            beforePut.accept(objectKey);
            putCalls++;
            if (failPutOn == putCalls) {
                throw new IllegalStateException("Put failed");
            }
            putTxActive.add(TransactionSynchronizationManager.isActualTransactionActive());
            values.put(objectKey, content.clone());
        }

        @Override
        public void delete(String objectKey) {
            deleteTxActive.add(TransactionSynchronizationManager.isActualTransactionActive());
            values.remove(objectKey);
        }
    }
}
