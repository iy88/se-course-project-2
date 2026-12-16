package io.github.iy88.project2.material.extraction;

import io.github.iy88.project2.material.kernel.MaterialExtractionState;
import io.github.iy88.project2.material.kernel.MaterialFailure;
import io.github.iy88.project2.material.kernel.MaterialUploadState;
import io.github.iy88.project2.material.kernel.MaterialVersionStatus;
import io.github.iy88.project2.material.kernel.MaterialViews;
import io.github.iy88.project2.material.tasks.MaterialTasks;
import io.github.iy88.project2.material.upload.MaterialObjectRepository;
import io.github.iy88.project2.material.upload.MaterialObjectStorage;
import io.github.iy88.project2.material.version.MaterialFileEntity;
import io.github.iy88.project2.material.version.MaterialFileRepository;
import io.github.iy88.project2.material.version.MaterialVersionEntity;
import io.github.iy88.project2.material.version.MaterialVersionRepository;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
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
    private static final int MAX_AUTOMATIC_RETRIES = 3;
    private static final Duration SINGLE_FILE_TIMEOUT = Duration.ofSeconds(120);

    private final MaterialExtractionRepository extractions;
    private final MaterialExtractionBlockRepository blocks;
    private final MaterialFileRepository files;
    private final MaterialVersionRepository versions;
    private final MaterialObjectRepository objects;
    private final MaterialObjectStorage storage;
    private final MaterialTextExtractor extractor;
    private final MaterialTasks tasks;
    private final long maxReadBytes;

    public MaterialExtractions(MaterialExtractionRepository extractions, MaterialExtractionBlockRepository blocks,
            MaterialFileRepository files, MaterialVersionRepository versions, MaterialObjectRepository objects,
            MaterialObjectStorage storage, MaterialTextExtractor extractor, MaterialTasks tasks,
            @Value("${MATERIAL_EXTRACTION_MAX_BYTES:67108864}") long maxReadBytes) {
        this.extractions = extractions;
        this.blocks = blocks;
        this.files = files;
        this.versions = versions;
        this.objects = objects;
        this.storage = storage;
        this.extractor = extractor;
        this.tasks = tasks;
        this.maxReadBytes = maxReadBytes;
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

    @Transactional(readOnly = true)
    public MaterialExtractionEntity latest(UUID versionId) {
        return extractions.latest(versionId).orElse(null);
    }

    /** Deletes blocks of every earlier attempt after an editable file is replaced. */
    @Transactional
    public void discardForReplacement(UUID versionId) {
        for (MaterialExtractionEntity extraction : extractions.byVersion(versionId)) {
            blocks.deleteByExtraction(extraction.id());
        }
    }

    @Transactional(readOnly = true)
    public MaterialViews.Extraction view(UUID versionId) {
        MaterialExtractionEntity extraction = extractions.latest(versionId).orElse(null);
        if (extraction == null) {
            return new MaterialViews.Extraction(versionId, MaterialExtractionState.WAITING, null, 0, null, null,
                    0, 0, List.of(), List.of());
        }
        boolean currentSource = currentSource(versionId, extraction);
        MaterialExtractionState state = extraction.status() == MaterialExtractionState.READY && !currentSource
                ? MaterialExtractionState.WAITING : extraction.status();
        List<MaterialViews.ExtractionBlock> views = new ArrayList<>();
        if (state == MaterialExtractionState.READY) {
            for (MaterialExtractionBlockEntity block : blocks.byExtraction(extraction.id())) {
                views.add(new MaterialViews.ExtractionBlock(blockId(extraction.id(), block.ordinal()),
                        block.fileId(), block.objectId(), fileName(block.fileId()), block.ordinal(),
                        block.unitType(), block.unitRef(), block.text(), List.of()));
            }
        }
        return new MaterialViews.Extraction(versionId, state,
                extraction.sourceFileSetFingerprint(), extraction.attempt(), extraction.extractorName(),
                extraction.extractorVersion(), extraction.blockCount() == null ? 0 : extraction.blockCount(),
                extraction.charCount() == null ? 0 : extraction.charCount(), views, List.of());
    }

    private boolean currentSource(UUID versionId, MaterialExtractionEntity extraction) {
        MaterialFileEntity file = files.active(versionId, false).orElse(null);
        return file != null && file.objectId() != null
                && extraction.sourceFileSetFingerprint().equals(fingerprint(file));
    }

    /**
     * Runs one claimed extraction attempt. The caller acknowledges the message after this
     * transaction commits; stale attempts only end their own record.
     */
    @Transactional
    public void run(UUID versionId, int attempt, Instant now) {
        MaterialExtractionEntity extraction = extractions.attempt(versionId, attempt).orElse(null);
        if (extraction == null || extraction.status() != MaterialExtractionState.WAITING) {
            return;
        }
        MaterialVersionEntity version = versions.find(versionId, false).orElse(null);
        MaterialFileEntity file = files.active(versionId, true).orElse(null);
        if (version == null || file == null || file.objectId() == null) {
            extraction.failed("The confirmed original is missing.", now);
            return;
        }
        if (!extraction.sourceFileSetFingerprint().equals(fingerprint(file))) {
            return;
        }
        extraction.start(now, now.plus(SINGLE_FILE_TIMEOUT), "project2-material-text", "1");
        byte[] content = read(file);
        if (content == null) {
            failOrRetry(extraction, version, file, "The original object could not be read.", now);
            return;
        }
        try {
            MaterialTextExtractor.Result result = extractor.extract(file.fileName(), file.mediaType(), content);
            blocks.deleteByExtraction(extraction.id());
            int ordinal = 1;
            long chars = 0;
            for (MaterialTextExtractor.Unit unit : result.units()) {
                blocks.persist(new MaterialExtractionBlockEntity(extraction.id(), ordinal, unit.unitType(),
                        unit.unitRef(), file.id(), file.objectId(), unit.text()));
                chars += unit.text().length();
                ordinal++;
            }
            extraction.ready(result.units().size(), (int) Math.min(Integer.MAX_VALUE, chars),
                    contentHash(result.units()), now);
            file.extraction(MaterialExtractionState.READY);
        } catch (PermanentExtractionException permanent) {
            extraction.failed(permanent.getMessage(), now);
            file.extraction(MaterialExtractionState.FAILED);
        } catch (RuntimeException unexpected) {
            LOG.warn("Material extraction failed ({})", unexpected.getClass().getSimpleName());
            failOrRetry(extraction, version, file, "Extraction failed.", now);
        }
    }

    private void failOrRetry(MaterialExtractionEntity extraction, MaterialVersionEntity version,
            MaterialFileEntity file, String reason, Instant now) {
        List<MaterialExtractionEntity> sourceAttempts = extractions.byVersion(version.id()).stream()
                .filter(attempt -> extraction.sourceFileSetFingerprint().equals(attempt.sourceFileSetFingerprint()))
                .toList();
        int completedAttempts = sourceAttempts.size();
        extraction.failed(reason, now);
        if (completedAttempts > MAX_AUTOMATIC_RETRIES) {
            file.extraction(MaterialExtractionState.FAILED);
            return;
        }
        int nextAttempt = sourceAttempts.stream().mapToInt(MaterialExtractionEntity::attempt).max().orElse(-1) + 1;
        Instant due = now.plus(backoff(completedAttempts - 1));
        var next = new MaterialExtractionEntity(UUID.randomUUID(), version.id(), version.materialId(),
                extraction.sourceFileSetFingerprint(), nextAttempt, now);
        next.nextAttemptAt(due);
        extractions.persist(next);
        file.extraction(MaterialExtractionState.WAITING);
        tasks.extraction(version.id(), nextAttempt, nextAttempt + 1, due);
    }

    private static Duration backoff(int attempt) {
        return switch (attempt) {
            case 0 -> Duration.ofSeconds(5);
            case 1 -> Duration.ofSeconds(30);
            default -> Duration.ofSeconds(120);
        };
    }

    private byte[] read(MaterialFileEntity file) {
        try {
            var stored = objects.find(file.objectId(), false).orElse(null);
            if (stored == null) {
                return null;
            }
            byte[][] holder = new byte[1][];
            storage.read(stored.objectKey(), maxReadBytes, content -> holder[0] = content);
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

    private static String contentHash(List<MaterialTextExtractor.Unit> units) {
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

    public static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable.", missing);
        }
    }
}
