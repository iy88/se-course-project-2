package io.github.iy88.project2.material.extraction;

import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.GuardedWork;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.runtime.WorkLease;
import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectEntity;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owns the extraction result state of a material version. Blocks are written once per attempt and
 * never truncated to a retrieval chunk size; retrieval slices are derived by the search slice.
 */
@Service
public class MaterialExtractions {
    private static final Logger LOG = LoggerFactory.getLogger(MaterialExtractions.class);

    private final MaterialExtractionRepository extractions;
    private final MaterialExtractionBlockRepository blocks;
    private final MaterialExtractionImageRepository images;
    private final MaterialExtractionBlockImageRepository blockImages;
    private final MaterialFileRepository files;
    private final MaterialVersionRepository versions;
    private final MaterialObjectRepository objects;
    private final MaterialObjectStorage storage;
    private final MaterialTextExtractor extractor;
    private final MaterialImageExtractor imageExtractor;
    private static final Duration DERIVED_CLEANUP_GRACE = Duration.ofMinutes(30);
    public static final Duration NO_PROGRESS_TIMEOUT = Duration.ofMinutes(5);

    private final MaterialTasks tasks;
    private final RuntimeStateStore runtime;
    private final MaterialExtractionLimits limits;
    private final Clock clock;
    private final Duration claimTimeout;
    private final org.springframework.transaction.support.TransactionTemplate requiresNewTx;
    private final org.springframework.transaction.support.TransactionTemplate notSupportedTx;

    @org.springframework.beans.factory.annotation.Autowired
    public MaterialExtractions(MaterialExtractionRepository extractions, MaterialExtractionBlockRepository blocks,
            MaterialExtractionImageRepository images, MaterialExtractionBlockImageRepository blockImages,
            MaterialFileRepository files, MaterialVersionRepository versions, MaterialObjectRepository objects,
            MaterialObjectStorage storage, MaterialTextExtractor extractor, MaterialImageExtractor imageExtractor,
            MaterialTasks tasks, MaterialExtractionLimits limits, RuntimeStateStore runtime,
            org.springframework.transaction.PlatformTransactionManager transactionManager, Clock clock,
            @Value("${MATERIAL_EXTRACTION_CLAIM_TIMEOUT_MS:120000}") long claimTimeoutMs) {
        this.extractions = extractions;
        this.blocks = blocks;
        this.images = images;
        this.blockImages = blockImages;
        this.files = files;
        this.versions = versions;
        this.objects = objects;
        this.storage = storage;
        this.extractor = extractor;
        this.imageExtractor = imageExtractor;
        this.tasks = tasks;
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.limits = limits;
        this.clock = clock;
        if (claimTimeoutMs < 1) {
            throw new IllegalArgumentException("Material extraction claim timeout must be positive.");
        }
        this.claimTimeout = Duration.ofMillis(claimTimeoutMs);
        this.requiresNewTx = transactionManager == null ? null : newTemplate(transactionManager,
                org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.notSupportedTx = transactionManager == null ? null : newTemplate(transactionManager,
                org.springframework.transaction.TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    public MaterialExtractions(MaterialExtractionRepository extractions, MaterialExtractionBlockRepository blocks,
            MaterialExtractionImageRepository images, MaterialExtractionBlockImageRepository blockImages,
            MaterialFileRepository files, MaterialVersionRepository versions, MaterialObjectRepository objects,
            MaterialObjectStorage storage, MaterialTextExtractor extractor, MaterialImageExtractor imageExtractor,
            MaterialTasks tasks, MaterialExtractionLimits limits, RuntimeStateStore runtime) {
        this(extractions, blocks, images, blockImages, files, versions, objects, storage, extractor, imageExtractor,
                tasks, limits, runtime, null, null, 120_000);
    }

    private static org.springframework.transaction.support.TransactionTemplate newTemplate(
            org.springframework.transaction.PlatformTransactionManager manager, int propagation) {
        var template = new org.springframework.transaction.support.TransactionTemplate(manager);
        template.setPropagationBehavior(propagation);
        return template;
    }

    /** Creates the next extraction attempt for the frozen file set and registers its task. */
    @Transactional
    public MaterialExtractionEntity schedule(MaterialVersionEntity version, MaterialFileEntity file,
            String fingerprint, Instant now) {
        int attempt = extractions.latest(version.id()).map(existing -> existing.attempt() + 1).orElse(0);
        var extraction = new MaterialExtractionEntity(UUID.randomUUID(), version.id(), version.materialId(),
                fingerprint, attempt, now);
        extractions.persist(extraction);
        file.extraction(MaterialExtractionState.WAITING);
        // Each attempt is its own outbox dispatch; the business version id stays the task identity.
        tasks.extraction(version.id(), attempt, attempt + 1, now);
        return extraction;
    }

    @Transactional
    public MaterialExtractionEntity retry(UUID versionId, UUID fileId, Instant now) {
        MaterialVersionEntity version = versions.require(versionId, true);
        if (!version.status().editable() && version.status() != MaterialVersionStatus.PENDING_REVIEW) {
            throw MaterialFailure.conflict("VERSION_FROZEN", "The material version is no longer editable.");
        }
        MaterialFileEntity file = files.active(versionId, true)
                .orElseThrow(() -> MaterialFailure.conflict("NO_FILE", "The material version has no file."));
        if (fileId != null && !file.id().equals(fileId)) {
            throw MaterialFailure.notFound("MATERIAL_FILE_NOT_FOUND", "Material file not found.");
        }
        if (file.uploadState() != MaterialUploadState.CONFIRMED) {
            throw MaterialFailure.conflict("FILE_NOT_CONFIRMED", "Confirm the uploaded file first.");
        }
        MaterialExtractionEntity latest = extractions.latest(versionId).orElse(null);
        if (latest == null) {
            return schedule(version, file, fingerprint(file), now);
        }
        if (latest.status() == MaterialExtractionState.READY) {
            return latest;
        }
        if (latest.status() == MaterialExtractionState.RUNNING) {
            throw MaterialFailure.conflict("EXTRACTION_NOT_RETRYABLE", "Extraction is already running.");
        }
        return schedule(version, file, latest.sourceFileSetFingerprint(), now);
    }

    /** Ends an expired worker claim and registers the bounded retry for the same confirmed file. */
    @Transactional
    public boolean recoverExpiredClaim(UUID versionId, int attempt, Instant now, Duration claimTimeout) {
        MaterialExtractionEntity extraction = extractions.attempt(versionId, attempt).orElse(null);
        if (extraction == null || extraction.status() != MaterialExtractionState.RUNNING
                || extraction.leaseLiveAt(now.minus(claimTimeout))) {
            return false;
        }
        MaterialExtractionEntity latest = extractions.latest(versionId).orElse(null);
        if (latest != null && !latest.id().equals(extraction.id())) {
            extraction.failed("The extraction attempt was superseded.", now);
            return false;
        }
        MaterialVersionEntity version = versions.find(versionId, false).orElse(null);
        MaterialFileEntity file = files.active(versionId, true).orElse(null);
        if (version == null || !eligibleVersion(version) || file == null
                || file.uploadState() != MaterialUploadState.CONFIRMED || file.objectId() == null
                || !extraction.sourceFileSetFingerprint().equals(fingerprint(file))) {
            extraction.failed("The extraction claim expired.", now);
            return false;
        }
        failOrRetry(extraction, version, file, "The extraction claim expired.", now);
        return true;
    }

    @Transactional(readOnly = true)
    public MaterialExtractionEntity latest(UUID versionId) {
        return extractions.latest(versionId).orElse(null);
    }

    /** Deletes blocks of every earlier attempt after an editable file is replaced. */
    @Transactional
    public void discardForReplacement(UUID versionId) {
        Instant now = Instant.now();
        for (MaterialExtractionEntity extraction : extractions.byVersion(versionId)) {
            for (MaterialExtractionImageEntity image : images.byExtraction(extraction.id())) {
                if (image.sourceObjectId().equals(image.derivedObjectId())) {
                    continue;
                }
                objects.find(image.derivedObjectId(), true).ifPresent(object -> {
                    if ("CONFIRMED".equals(object.objectStatus())) {
                        object.cleanupPending();
                        tasks.cleanup(object.id(), object.objectKey(), now);
                    }
                });
            }
            blockImages.deleteByExtraction(extraction.id());
            blocks.deleteByExtraction(extraction.id());
            images.deleteByExtraction(extraction.id());
        }
    }

    @Transactional(readOnly = true)
    public MaterialViews.Extraction view(UUID versionId) {
        MaterialExtractionEntity extraction = extractions.latest(versionId).orElse(null);
        if (extraction == null) {
            return new MaterialViews.Extraction(versionId, MaterialExtractionState.WAITING, null, 0, null, null,
                    0, 0, List.of());
        }
        boolean currentSource = currentSource(versionId, extraction);
        MaterialExtractionState state = extraction.status() == MaterialExtractionState.READY && !currentSource
                ? MaterialExtractionState.WAITING : extraction.status();
        List<MaterialViews.ExtractionBlock> views = new ArrayList<>();
        if (state == MaterialExtractionState.READY) {
            for (MaterialExtractionBlockEntity block : blocks.byExtraction(extraction.id())) {
                views.add(new MaterialViews.ExtractionBlock(blockId(extraction.id(), block.ordinal()),
                        block.fileId(), block.objectId(), fileName(block.fileId()), block.ordinal(),
                        block.unitType(), block.unitRef(), block.text()));
            }
        }
        return new MaterialViews.Extraction(versionId, state,
                extraction.sourceFileSetFingerprint(), extraction.attempt(), extraction.extractorName(),
                extraction.extractorVersion(), extraction.blockCount() == null ? 0 : extraction.blockCount(),
                extraction.charCount() == null ? 0 : extraction.charCount(), views);
    }

    private boolean currentSource(UUID versionId, MaterialExtractionEntity extraction) {
        MaterialFileEntity file = files.active(versionId, false).orElse(null);
        return file != null && file.objectId() != null
                && extraction.sourceFileSetFingerprint().equals(fingerprint(file));
    }

    /**
     * The attempt row is the durable claim. Return false while another delivery owns a live claim.
     * External reads and parsing run without a database transaction.
     */
    public boolean run(UUID versionId, int attempt, UUID recoveryEpoch, Instant now) {
        Objects.requireNonNull(recoveryEpoch, "recoveryEpoch");
        return Boolean.TRUE.equals(runWithoutTx(() -> {
            ClaimResult result = runNewTx(() -> claim(versionId, attempt, recoveryEpoch, now));
            if (result.claim() != null) {
                execute(result.claim(), now);
            }
            return result.settled();
        }));
    }

    private ClaimResult claim(UUID versionId, int attempt, UUID recoveryEpoch, Instant now) {
        if (!currentRecovery(recoveryEpoch)) {
            return ClaimResult.SKIPPED;
        }
        MaterialExtractionEntity extraction = extractions.attempt(versionId, attempt).orElse(null);
        if (extraction == null) {
            return ClaimResult.SKIPPED;
        }
        if (extraction.status() == MaterialExtractionState.RUNNING) {
            return settleRunningClaim(extraction, currentTime(now));
        }
        if (extraction.status() != MaterialExtractionState.WAITING) {
            return ClaimResult.SKIPPED;
        }
        if (!isLatest(extraction)) {
            extraction.failed("The extraction attempt was superseded.", now);
            return ClaimResult.SKIPPED;
        }
        MaterialVersionEntity version = versions.find(versionId, false).orElse(null);
        MaterialFileEntity file = files.active(versionId, true).orElse(null);
        if (version == null || file == null || file.objectId() == null) {
            extraction.failed("The confirmed original is missing.", now);
            return ClaimResult.SKIPPED;
        }
        if (!matchesSource(version, file, extraction.sourceFileSetFingerprint())) {
            return ClaimResult.SKIPPED;
        }
        var object = objects.find(file.objectId(), false).orElse(null);
        Instant startedAt = currentTime(now);
        extraction.start(startedAt, "project2-material-text", "1");
        file.extraction(MaterialExtractionState.RUNNING);
        Claim claim = new Claim(versionId, attempt, extraction.id(), recoveryEpoch, file,
                object == null ? null : object.objectKey());
        return new ClaimResult(claim, true);
    }

    private ClaimResult settleRunningClaim(MaterialExtractionEntity extraction, Instant now) {
        if (extraction.leaseLiveAt(now.minus(claimTimeout))) {
            return ClaimResult.DEFERRED;
        }
        recoverExpiredClaim(extraction.materialVersionId(), extraction.attempt(), now, claimTimeout);
        return ClaimResult.SKIPPED;
    }

    private void execute(Claim claim, Instant fallbackTime) {
        try (WorkLease lease = WorkLease.start(WorkLease.interval(claimTimeout), NO_PROGRESS_TIMEOUT,
                () -> renew(claim, fallbackTime))) {
            execute(claim, fallbackTime, lease);
        }
    }

    private void execute(Claim claim, Instant fallbackTime, WorkLease lease) {
        PreparedExtraction prepared;
        try {
            prepared = prepareExtraction(claim, fallbackTime, lease);
        } catch (PermanentExtractionException permanent) {
            lease.check();
            finish(claim, fallbackTime, null, permanent.getMessage(), true);
            return;
        } catch (RuntimeException unexpected) {
            lease.check();
            LOG.warn("Material extraction failed ({})", unexpected.getClass().getSimpleName());
            finish(claim, fallbackTime, null, "Extraction failed.", false);
            return;
        }
        lease.check();
        finish(claim, fallbackTime, prepared, "The original object could not be read.", false);
    }

    private boolean renew(Claim claim, Instant fallbackTime) {
        return Boolean.TRUE.equals(runNewTx(() -> {
            if (!currentRecovery(claim.recoveryEpoch())) {
                return false;
            }
            MaterialExtractionEntity extraction = extractions.attempt(claim.versionId(), claim.attempt()).orElse(null);
            Instant now = currentTime(fallbackTime);
            if (!owns(extraction, claim, now) || !isLatest(extraction)) {
                return false;
            }
            extraction.renewLease(now);
            return true;
        }));
    }

    private void finish(Claim claim, Instant fallbackTime, PreparedExtraction prepared,
            String failure, boolean permanent) {
        runNewTx(() -> {
            if (!currentRecovery(claim.recoveryEpoch())) {
                return null;
            }
            MaterialExtractionEntity extraction = extractions.attempt(claim.versionId(), claim.attempt()).orElse(null);
            if (!owns(extraction, claim, currentTime(fallbackTime))) {
                return null;
            }
            MaterialVersionEntity version = versions.find(claim.versionId(), false).orElse(null);
            MaterialFileEntity file = files.active(claim.versionId(), true).orElse(null);
            Instant now = currentTime(fallbackTime);
            if (!owns(extraction, claim, now)) {
                return null;
            }
            if (!isLatest(extraction) || version == null || file == null
                    || !matchesSource(version, file, extraction.sourceFileSetFingerprint())) {
                extraction.failed("The extraction attempt was superseded.", now);
                return null;
            }
            if (permanent) {
                extraction.failed(failure, now);
                file.extraction(MaterialExtractionState.FAILED);
                return null;
            }
            if (prepared == null) {
                failOrRetry(extraction, version, file, failure, now);
                return null;
            }
            List<LockedDerivedImage> locked = lockStagedImages(extraction.id(), prepared.staged());
            if (locked == null) {
                failOrRetry(extraction, version, file, "The derived image staging expired.", now);
                return null;
            }
            persistExtraction(extraction, file, prepared.units(), locked, now);
            return null;
        });
    }

    private boolean currentRecovery(UUID recoveryEpoch) {
        return runtime.lockCurrent().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(state -> state.recoveryEpoch().equals(recoveryEpoch)).orElse(false);
    }

    private boolean owns(MaterialExtractionEntity extraction, Claim claim, Instant now) {
        return extraction != null && extraction.id().equals(claim.extractionId())
                && extraction.leaseLiveAt(now.minus(claimTimeout));
    }

    private boolean isLatest(MaterialExtractionEntity extraction) {
        return extractions.latest(extraction.materialVersionId())
                .map(latest -> latest.id().equals(extraction.id())).orElse(true);
    }

    private Instant currentTime(Instant fallback) {
        return clock == null ? fallback : clock.instant();
    }

    private PreparedExtraction prepareExtraction(Claim claim, Instant fallbackTime, WorkLease lease) {
        MaterialFileEntity file = claim.file();
        byte[] content = read(claim.objectKey(), file.sizeBytes());
        lease.progress();
        if (content == null) {
            return null;
        }
        if (content.length != file.sizeBytes()) {
            throw new PermanentExtractionException(
                    "The original object size does not match the confirmed size.");
        }
        MaterialTextExtractor.Result result = lease.during(
                () -> extractor.extract(file.fileName(), file.mediaType(), content));
        lease.progress();
        MaterialImageExtractor.Result imageResult = lease.during(() -> imageResult(file, content));
        lease.progress();
        List<MaterialTextExtractor.Unit> units = mergeUnits(file, result, imageResult);
        List<StagedDerivedImage> staged = stageDerivedImages(claim, imageResult, fallbackTime, lease);
        return new PreparedExtraction(units, staged);
    }

    private void persistExtraction(MaterialExtractionEntity extraction, MaterialFileEntity file,
            List<MaterialTextExtractor.Unit> units, List<LockedDerivedImage> derived, Instant now) {
        Map<String, MaterialExtractionBlockEntity> byLocator = writeBlocks(extraction, file, units);
        persistImages(extraction, file, derived, byLocator);
        long chars = units.stream().mapToLong(unit -> unit.text().length()).sum();
        extraction.ready(units.size(), (int) Math.min(Integer.MAX_VALUE, chars), contentHash(units), now);
        file.extraction(MaterialExtractionState.READY);
    }

    private MaterialImageExtractor.Result imageResult(MaterialFileEntity file, byte[] content) {
        MaterialImageExtractor.Result extracted = imageExtractor == null
                ? new MaterialImageExtractor.Result(List.of())
                : imageExtractor.extract(file.fileName(), file.mediaType(), content);
        return extracted == null ? new MaterialImageExtractor.Result(List.of()) : extracted;
    }

    private List<MaterialTextExtractor.Unit> mergeUnits(MaterialFileEntity file,
            MaterialTextExtractor.Result result, MaterialImageExtractor.Result imageResult) {
        List<MaterialTextExtractor.Unit> units = new ArrayList<>(result.units());
        Set<String> locators = new HashSet<>();
        for (MaterialTextExtractor.Unit unit : units) {
            locators.add(unit.unitType() + "|" + unit.unitRef());
        }
        for (MaterialImageExtractor.ExtractedImage image : imageResult.images()) {
            if (image != null && locators.add(image.unitType() + "|" + image.unitRef())) {
                units.add(new MaterialTextExtractor.Unit(image.unitType(), image.unitRef(),
                        file.fileName() + " " + image.unitRef()));
            }
        }
        return units;
    }

    private Map<String, MaterialExtractionBlockEntity> writeBlocks(MaterialExtractionEntity extraction,
            MaterialFileEntity file, List<MaterialTextExtractor.Unit> units) {
        blocks.deleteByExtraction(extraction.id());
        images.deleteByExtraction(extraction.id());
        blockImages.deleteByExtraction(extraction.id());
        int ordinal = 1;
        Map<String, MaterialExtractionBlockEntity> byLocator = new HashMap<>();
        for (MaterialTextExtractor.Unit unit : units) {
            MaterialExtractionBlockEntity block = new MaterialExtractionBlockEntity(extraction.id(), ordinal,
                    unit.unitType(), unit.unitRef(), file.id(), file.objectId(), unit.text());
            blocks.persist(block);
            byLocator.putIfAbsent(unit.unitType() + "|" + unit.unitRef(), block);
            ordinal++;
        }
        blocks.flush();
        return byLocator;
    }

    private void persistImages(MaterialExtractionEntity extraction, MaterialFileEntity file,
            List<LockedDerivedImage> derived, Map<String, MaterialExtractionBlockEntity> byLocator) {
        if (file.mediaType() != null && file.mediaType().startsWith("image/")) {
            MaterialExtractionBlockEntity block = byLocator.get("FILE_NAME|file=" + file.fileName());
            MaterialObjectEntity original = objects.find(file.objectId(), false).orElse(null);
            if (block != null && original != null && original.checksum() != null) {
                MaterialExtractionImageEntity image = new MaterialExtractionImageEntity(UUID.randomUUID(),
                        extraction.id(), extraction.attempt(), file.id(), file.objectId(), file.objectId(),
                        "FILE_NAME", block.unitRef(), 1, "ORIGINAL", file.mediaType(), original.checksum());
                images.persist(image);
                linkBlockImage(extraction, block, image, file, "LOCATION", 1);
            }
        }
        for (LockedDerivedImage item : derived) {
            item.object().confirm(item.image().content().length, item.image().checksum(), "SHA-256",
                    item.image().mediaType());
            MaterialExtractionImageEntity image = new MaterialExtractionImageEntity(UUID.randomUUID(),
                    extraction.id(), extraction.attempt(), file.id(), file.objectId(), item.object().id(),
                    item.image().unitType(), item.image().unitRef(), item.image().imageOrdinal(), "DERIVED",
                    item.image().mediaType(), item.image().checksum());
            images.persist(image);
            MaterialExtractionBlockEntity block = byLocator.get(
                    item.image().unitType() + "|" + item.image().unitRef());
            if (block != null) {
                linkBlockImage(extraction, block, image, file, "LOCATION", item.image().imageOrdinal());
            }
        }
    }

    private List<LockedDerivedImage> lockStagedImages(UUID extractionId, List<StagedDerivedImage> staged) {
        List<LockedDerivedImage> locked = new ArrayList<>(staged.size());
        for (StagedDerivedImage item : staged) {
            MaterialObjectEntity object = objects.find(item.objectId(), true).orElse(null);
            if (object == null || !object.stagedFor(extractionId, item.epoch()) || object.derivedPutPending()) {
                return null;
            }
            locked.add(new LockedDerivedImage(object, item.image()));
        }
        return locked;
    }

    private List<StagedDerivedImage> stageDerivedImages(Claim claim,
            MaterialImageExtractor.Result imageResult, Instant fallbackTime, WorkLease lease) {
        List<StagedDerivedImage> staged = new ArrayList<>();
        UUID epoch = UUID.randomUUID();
        Instant now = currentTime(fallbackTime);
        Instant expiresAt = now.plus(DERIVED_CLEANUP_GRACE);
        try {
            for (MaterialImageExtractor.ExtractedImage derived : imageResult.images()) {
                lease.progress();
                if (derived == null || derived.content().length == 0) {
                    continue;
                }
                UUID objectId = UUID.randomUUID();
                String objectKey = storage.allocateKey(objectId);
                MaterialObjectEntity object = new MaterialObjectEntity(objectId, objectKey, derived.mediaType(), now);
                object.stage(claim.extractionId(), epoch, expiresAt);
                runNewTx(() -> {
                    requireStagingClaim(claim, fallbackTime);
                    objects.persist(object);
                    // The stage row and cleanup intent survive a publication rollback together.
                    tasks.cleanup(objectId, objectKey, expiresAt);
                    return null;
                });
                staged.add(new StagedDerivedImage(objectId, objectKey, epoch, derived));
            }
            runWithoutTx(() -> {
                try {
                    for (StagedDerivedImage item : staged) {
                        lease.progress();
                        putStagedImage(claim, item, fallbackTime);
                        lease.progress();
                    }
                } catch (IOException unavailable) {
                    throw new IllegalStateException("Derived material image storage failed.", unavailable);
                }
                return null;
            });
        } catch (RuntimeException failure) {
            deleteUploadedQuietly(claim, staged);
            throw failure;
        }
        return staged;
    }

    private void requireStagingClaim(Claim claim, Instant fallbackTime) {
        requireCurrentRecovery(claim);
        MaterialExtractionEntity extraction = extractions.attempt(claim.versionId(), claim.attempt()).orElse(null);
        if (!owns(extraction, claim, currentTime(fallbackTime)) || !isLatest(extraction)) {
            throw new IllegalStateException("Material extraction claim is stale.");
        }
    }

    private void requireCurrentRecovery(Claim claim) {
        if (!currentRecovery(claim.recoveryEpoch())) {
            throw new IllegalStateException("Material extraction recovery epoch is no longer open.");
        }
    }

    private void putStagedImage(Claim claim, StagedDerivedImage item, Instant fallbackTime) throws IOException {
        UUID extractionId = claim.extractionId();
        runNewTx(() -> {
            requireStagingClaim(claim, fallbackTime);
            objects.find(item.objectId(), true).orElseThrow().startDerivedPut(extractionId, item.epoch());
            return null;
        });
        GuardedWork.checkCurrent();
        storage.put(item.objectKey(), item.image().mediaType(), item.image().content());
        runNewTx(() -> {
            // An uncertain PUT remains eligible for durable cleanup if recovery began during the call.
            requireCurrentRecovery(claim);
            var object = objects.find(item.objectId(), true).orElseThrow();
            object.finishDerivedPut(extractionId, item.epoch());
            if (!object.stagedFor(extractionId, item.epoch())) {
                // Cleanup may have deleted the key before the provider acknowledged this PUT.
                object.claimCleanup();
                tasks.cleanup(object.id(), object.objectKey(), currentTime(fallbackTime));
            }
            return null;
        });
    }

    private void deleteUploadedQuietly(Claim claim, List<StagedDerivedImage> staged) {
        if (staged.isEmpty()) {
            return;
        }
        try {
            runWithoutTx(() -> {
                for (StagedDerivedImage item : staged) {
                    if (!Boolean.TRUE.equals(runNewTx(() -> currentRecovery(claim.recoveryEpoch())))) {
                        return null;
                    }
                    try {
                        GuardedWork.checkCurrent();
                        storage.delete(item.objectKey());
                    } catch (IOException | RuntimeException failure) {
                        LOG.debug("Derived object cleanup deferred to scheduled task ({})",
                                failure.getClass().getSimpleName());
                    }
                }
                return null;
            });
        } catch (RuntimeException failure) {
            LOG.debug("Derived object cleanup suspension deferred ({})", failure.getClass().getSimpleName());
        }
    }

    private <T> T runNewTx(java.util.function.Supplier<T> work) {
        if (requiresNewTx == null) {
            return work.get();
        }
        return requiresNewTx.execute(status -> {
            GuardedWork.checkCurrent();
            T result = work.get();
            GuardedWork.checkCurrent();
            return result;
        });
    }

    private <T> T runWithoutTx(java.util.function.Supplier<T> work) {
        return notSupportedTx == null ? work.get() : notSupportedTx.execute(status -> work.get());
    }

    private record ClaimResult(Claim claim, boolean settled) {
        private static final ClaimResult SKIPPED = new ClaimResult(null, true);
        private static final ClaimResult DEFERRED = new ClaimResult(null, false);
    }

    private record Claim(UUID versionId, int attempt, UUID extractionId, UUID recoveryEpoch, MaterialFileEntity file,
            String objectKey) { }

    private record StagedDerivedImage(UUID objectId, String objectKey, UUID epoch,
            MaterialImageExtractor.ExtractedImage image) { }

    private record LockedDerivedImage(MaterialObjectEntity object, MaterialImageExtractor.ExtractedImage image) { }

    private record PreparedExtraction(List<MaterialTextExtractor.Unit> units,
            List<StagedDerivedImage> staged) { }

    private void linkBlockImage(MaterialExtractionEntity extraction, MaterialExtractionBlockEntity block,
            MaterialExtractionImageEntity image, MaterialFileEntity file, String relationType, int ordinal) {
        blockImages.persist(new MaterialExtractionBlockImageEntity(UUID.randomUUID(), extraction.id(), block.id(),
                image.id(), file.id(), extraction.attempt(), relationType, ordinal));
    }

    private void failOrRetry(MaterialExtractionEntity extraction, MaterialVersionEntity version,
            MaterialFileEntity file, String reason, Instant now) {
        List<MaterialExtractionEntity> sourceAttempts = extractions.byVersion(version.id()).stream()
                .filter(attempt -> extraction.sourceFileSetFingerprint().equals(attempt.sourceFileSetFingerprint()))
                .toList();
        int completedAttempts = sourceAttempts.size();
        extraction.failed(reason, now);
        int retryIndex = completedAttempts - 1;
        if (retryIndex < 0 || retryIndex >= limits.retryDelays().size()) {
            file.extraction(MaterialExtractionState.FAILED);
            return;
        }
        int nextAttempt = sourceAttempts.stream().mapToInt(MaterialExtractionEntity::attempt).max().orElse(-1) + 1;
        Instant due = now.plus(limits.retryDelays().get(retryIndex));
        var next = new MaterialExtractionEntity(UUID.randomUUID(), version.id(), version.materialId(),
                extraction.sourceFileSetFingerprint(), nextAttempt, now);
        next.nextAttemptAt(due);
        extractions.persist(next);
        file.extraction(MaterialExtractionState.WAITING);
        tasks.extraction(version.id(), nextAttempt, nextAttempt + 1, due);
    }

    private byte[] read(String objectKey, long sizeBytes) {
        if (objectKey == null) {
            return null;
        }
        try {
            byte[][] holder = new byte[1][];
            storage.read(objectKey, sizeBytes, content -> holder[0] = content);
            return holder[0];
        } catch (IOException unavailable) {
            LOG.warn("Material object read failed ({})", unavailable.getClass().getSimpleName());
            return null;
        }
    }

    private String fileName(UUID fileId) {
        return files.find(fileId, false).map(MaterialFileEntity::fileName).orElse("");
    }

    public static String fingerprint(MaterialFileEntity file) {
        return fingerprint(file.id(), file.objectId());
    }

    public static String fingerprint(UUID fileId, UUID objectId) {
        return sha256(fileId + ":" + objectId);
    }

    /** Computes the exact digest frozen for the ordered extraction units. */
    public static String contentHash(List<MaterialTextExtractor.Unit> units) {
        StringBuilder builder = new StringBuilder();
        for (MaterialTextExtractor.Unit unit : units) {
            builder.append(unit.unitType()).append('|').append(unit.unitRef()).append('|')
                    .append(unit.text()).append('\n');
        }
        return sha256(builder.toString());
    }

    private static UUID blockId(UUID extractionId, int ordinal) {
        return UUID.nameUUIDFromBytes((extractionId + ":" + ordinal).getBytes(StandardCharsets.UTF_8));
    }

    private static boolean matchesSource(MaterialVersionEntity version, MaterialFileEntity file, String expected) {
        return eligibleVersion(version) && acceptsFingerprint(version, expected)
                && expected.equals(fingerprint(file));
    }

    static boolean acceptsFingerprint(MaterialVersionEntity version, String fingerprint) {
        return version.status() != MaterialVersionStatus.PENDING_REVIEW || version.fileSetFingerprint() == null
                || version.fileSetFingerprint().equals(fingerprint);
    }

    static boolean eligibleVersion(MaterialVersionEntity version) {
        return version.status() == MaterialVersionStatus.EDITING
                || version.status() == MaterialVersionStatus.PENDING_REVIEW;
    }

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }
}
