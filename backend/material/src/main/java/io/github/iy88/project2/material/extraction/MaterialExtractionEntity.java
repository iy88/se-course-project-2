package io.github.iy88.project2.material.extraction;

import io.github.iy88.project2.material.kernel.MaterialExtractionState;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "material_extraction", schema = "public")
public class MaterialExtractionEntity {
    @Id
    private UUID id;

    @Column(name = "material_version_id")
    private UUID materialVersionId;

    @Column(name = "material_id")
    private UUID materialId;

    @Column(name = "source_file_set_fingerprint")
    private String sourceFileSetFingerprint;

    private int attempt;

    @Enumerated(EnumType.STRING)
    @Column(name = "extraction_status")
    private MaterialExtractionState extractionStatus;

    @Column(name = "extractor_name")
    private String extractorName;

    @Column(name = "extractor_version")
    private String extractorVersion;

    @Column(name = "block_count")
    private Integer blockCount;

    @Column(name = "char_count")
    private Integer charCount;

    @Column(name = "content_hash")
    private String contentHash;

    @Column(name = "started_at")
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "failure_reason")
    private String failureReason;

    @Column(name = "dispatch_no")
    private int dispatchNo;

    @Column(name = "execution_epoch")
    private int executionEpoch;

    @Column(name = "deadline_at")
    private Instant deadlineAt;

    @Column(name = "created_at")
    private Instant createdAt;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    protected MaterialExtractionEntity() { }

    public MaterialExtractionEntity(UUID id, UUID materialVersionId, UUID materialId, String fingerprint,
            int attempt, Instant now) {
        this.id = id;
        this.materialVersionId = materialVersionId;
        this.materialId = materialId;
        this.sourceFileSetFingerprint = fingerprint;
        this.attempt = attempt;
        this.extractionStatus = MaterialExtractionState.WAITING;
        this.createdAt = now;
        this.nextAttemptAt = now;
    }

    public UUID id() {
        return id;
    }

    public UUID materialVersionId() {
        return materialVersionId;
    }

    public UUID materialId() {
        return materialId;
    }

    public String sourceFileSetFingerprint() {
        return sourceFileSetFingerprint;
    }

    public int attempt() {
        return attempt;
    }

    public MaterialExtractionState status() {
        return extractionStatus;
    }

    public String extractorName() {
        return extractorName;
    }

    public String extractorVersion() {
        return extractorVersion;
    }

    public Integer blockCount() {
        return blockCount;
    }

    public Integer charCount() {
        return charCount;
    }

    public String contentHash() {
        return contentHash;
    }

    public Instant startedAt() {
        return startedAt;
    }

    public Instant finishedAt() {
        return finishedAt;
    }

    public String failureReason() {
        return failureReason;
    }

    public int dispatchNo() {
        return dispatchNo;
    }

    public int executionEpoch() {
        return executionEpoch;
    }

    public Instant deadlineAt() {
        return deadlineAt;
    }

    public Instant nextAttemptAt() {
        return nextAttemptAt;
    }

    public void nextAttemptAt(Instant at) {
        this.nextAttemptAt = at;
    }

    public void start(Instant now, Instant deadline, String name, String version) {
        extractionStatus = MaterialExtractionState.RUNNING;
        startedAt = now;
        deadlineAt = deadline;
        extractorName = name;
        extractorVersion = version;
        executionEpoch++;
    }

    public void ready(int blocks, int chars, String hash, Instant now) {
        extractionStatus = MaterialExtractionState.READY;
        blockCount = blocks;
        charCount = chars;
        contentHash = hash;
        finishedAt = now;
        failureReason = null;
    }

    public void failed(String reason, Instant now) {
        extractionStatus = MaterialExtractionState.FAILED;
        failureReason = reason;
        finishedAt = now;
    }

    public void retry(Instant now) {
        extractionStatus = MaterialExtractionState.WAITING;
        startedAt = null;
        finishedAt = null;
        failureReason = null;
        deadlineAt = null;
        dispatchNo++;
    }
}
