package io.github.iy88.project2.qa.generation;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One persisted model stage task bound to a generation stage revision. */
@Entity
@Table(name = "qa_generation_model_stage", schema = "public")
public class QaGenerationModelStageEntity {
    public enum TaskState { QUEUED, RUNNING, SUCCEEDED, FAILED }

    @Id
    @Column(name = "task_id", nullable = false)
    private UUID taskId;

    @Column(name = "item_id", nullable = false)
    private UUID itemId;

    @Column(name = "generation_id", nullable = false)
    private UUID generationId;

    @Column(name = "stage_revision", nullable = false)
    private long stageRevision;

    @Enumerated(EnumType.STRING)
    @Column(name = "stage", nullable = false)
    private GenerationStage stage;

    @Column(name = "route", nullable = false)
    private String route;

    @Column(name = "dispatch_no", nullable = false)
    private int dispatchNo;

    @Column(name = "execution_epoch", nullable = false)
    private int executionEpoch;

    @Enumerated(EnumType.STRING)
    @Column(name = "task_state", nullable = false)
    private TaskState taskState;

    @Column(name = "fingerprint")
    private String fingerprint;

    @Column(name = "result_ref")
    private String resultRef;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "result_payload")
    private String resultPayload;

    @Column(name = "failure_code")
    private String failureCode;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "completion_applied_at")
    private Instant completionAppliedAt;

    protected QaGenerationModelStageEntity() {
    }

    public static QaGenerationModelStageEntity queued(UUID taskId, UUID itemId, UUID generationId,
            long stageRevision, GenerationStage stage, String route, int executionEpoch, Instant now) {
        QaGenerationModelStageEntity entity = new QaGenerationModelStageEntity();
        entity.taskId = Objects.requireNonNull(taskId, "taskId");
        entity.itemId = Objects.requireNonNull(itemId, "itemId");
        entity.generationId = Objects.requireNonNull(generationId, "generationId");
        if (stageRevision < 0) {
            throw new IllegalArgumentException("stageRevision must not be negative");
        }
        entity.stageRevision = stageRevision;
        entity.stage = Objects.requireNonNull(stage, "stage");
        if (route == null || route.isBlank()) {
            throw new IllegalArgumentException("route must not be blank");
        }
        entity.route = route;
        if (executionEpoch < 0) {
            throw new IllegalArgumentException("executionEpoch must not be negative");
        }
        entity.executionEpoch = executionEpoch;
        entity.dispatchNo = 1;
        entity.taskState = TaskState.QUEUED;
        entity.createdAt = Objects.requireNonNull(now, "now");
        entity.updatedAt = now;
        return entity;
    }

    public UUID taskId() { return taskId; }
    public UUID itemId() { return itemId; }
    public UUID generationId() { return generationId; }
    public long stageRevision() { return stageRevision; }
    public GenerationStage stage() { return stage; }
    public String route() { return route; }
    public int dispatchNo() { return dispatchNo; }
    public int executionEpoch() { return executionEpoch; }
    public TaskState taskState() { return taskState; }
    public String fingerprint() { return fingerprint; }
    public String resultRef() { return resultRef; }
    public String resultPayload() { return resultPayload; }
    public String failureCode() { return failureCode; }
    public Instant createdAt() { return createdAt; }
    public Instant updatedAt() { return updatedAt; }
    public Instant completionAppliedAt() { return completionAppliedAt; }

    /** CAS from QUEUED to RUNNING; duplicate deliveries never start a second outbound call. */
    public boolean beginRun(int expectedDispatchNo, Instant now) {
        if (taskState != TaskState.QUEUED || dispatchNo != expectedDispatchNo) {
            return false;
        }
        taskState = TaskState.RUNNING;
        updatedAt = Objects.requireNonNull(now, "now");
        return true;
    }

    public boolean succeed(String nextFingerprint, String nextResultRef, String payload, Instant now) {
        if (taskState != TaskState.RUNNING || nextFingerprint == null || nextFingerprint.isBlank()
                || nextResultRef == null || nextResultRef.isBlank()) {
            return false;
        }
        taskState = TaskState.SUCCEEDED;
        fingerprint = nextFingerprint;
        resultRef = nextResultRef;
        resultPayload = payload;
        failureCode = null;
        updatedAt = Objects.requireNonNull(now, "now");
        return true;
    }

    public boolean fail(String code, Instant now) {
        if (taskState != TaskState.RUNNING || code == null || code.isBlank()) {
            return false;
        }
        taskState = TaskState.FAILED;
        failureCode = code;
        resultRef = code;
        fingerprint = null;
        resultPayload = null;
        updatedAt = Objects.requireNonNull(now, "now");
        return true;
    }

    public boolean markCompletionApplied(Instant now) {
        if (completionAppliedAt != null) {
            return false;
        }
        completionAppliedAt = Objects.requireNonNull(now, "now");
        updatedAt = now;
        return true;
    }
}
