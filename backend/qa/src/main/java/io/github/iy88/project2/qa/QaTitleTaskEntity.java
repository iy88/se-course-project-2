package io.github.iy88.project2.qa;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "qa_title_task", schema = "public")
class QaTitleTaskEntity {
    @Id
    UUID id;
    @Column(name = "generation_id")
    UUID generationId;
    @Column(name = "dispatch_no")
    int dispatchNo;
    @Column(name = "task_state")
    String taskState;
    @Column(name = "call_id")
    UUID callId;
    @Column(name = "recover_at")
    Instant recoverAt;
    @Column(name = "ended_at")
    Instant endedAt;
    @Column(name = "failure_code")
    String failureCode;

    static QaTitleTaskEntity create(UUID generationId, Instant now) {
        var task = new QaTitleTaskEntity();
        task.id = UUID.randomUUID();
        task.generationId = generationId;
        task.schedule(now);
        return task;
    }

    void schedule(Instant now) {
        dispatchNo++;
        taskState = "PENDING";
        callId = null;
        recoverAt = now.plusSeconds(120);
    }

    void claim(Instant now) {
        taskState = "CLAIMED";
        callId = UUID.randomUUID();
        recoverAt = now.plusSeconds(60);
    }

    void limitRecovery(Instant deadline) {
        if (recoverAt.isAfter(deadline)) {
            recoverAt = deadline;
        }
    }

    void end(String state, String code, Instant now) {
        taskState = state;
        failureCode = code;
        endedAt = now;
        recoverAt = null;
    }
}
