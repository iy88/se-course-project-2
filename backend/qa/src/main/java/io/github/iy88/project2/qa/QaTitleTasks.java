package io.github.iy88.project2.qa;

import io.github.iy88.project2.qa.generation.GenerationOutbox;
import io.github.iy88.project2.qa.generation.QaGenerationEntity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** A claim can be redelivered until the send fence. After it, only a durable output can be replayed. */
@Service
public class QaTitleTasks {
    public record Claim(UUID taskId, UUID callId, QaSessionTitles.Input input) { }
    public record Due(UUID taskId, UUID callId, boolean sending) { }

    private final EntityManager em;
    private final QaSessionTitles titles;
    private final GenerationOutbox outbox;
    private final Clock clock;

    public QaTitleTasks(EntityManager em, QaSessionTitles titles, GenerationOutbox outbox, Clock clock) {
        this.em = em;
        this.titles = titles;
        this.outbox = outbox;
        this.clock = clock;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(UUID generationId, Instant now) {
        var task = QaTitleTaskEntity.create(generationId, now);
        em.persist(task);
        outbox.dispatchTitleInTx(task.id, task.dispatchNo, now);
    }

    @Transactional
    public Optional<Claim> claim(UUID id, int dispatchNo) {
        var task = lock(id);
        if (task == null || task.dispatchNo != dispatchNo || !"PENDING".equals(task.taskState)) {
            return Optional.empty();
        }
        var input = load(task);
        if (input.isEmpty()) {
            task.end("SKIPPED", null, clock.instant());
            return Optional.empty();
        }
        task.claim(clock.instant());
        return Optional.of(new Claim(task.id, task.callId, input.get()));
    }

    @Transactional
    public void beforeSend(Claim claim) {
        var task = lock(claim.taskId());
        Instant now = clock.instant();
        if (!owned(task, claim) || !"CLAIMED".equals(task.taskState) || !now.isBefore(task.recoverAt)
                || !titles.current(claim.input())) {
            throw new IllegalStateException("Title claim is no longer current");
        }
        task.taskState = "SENDING";
        task.recoverAt = now.plusSeconds(120);
    }

    @Transactional
    public void finish(Claim claim, String raw) {
        var task = lock(claim.taskId());
        if (owned(task, claim) && "SENDING".equals(task.taskState)) {
            publish(task, claim.input(), raw);
        }
    }

    @Transactional
    public void fail(Claim claim, boolean retryable) {
        var task = lock(claim.taskId());
        if (!owned(task, claim)) {
            return;
        }
        if (!titles.current(claim.input())) {
            task.end("SKIPPED", null, clock.instant());
        } else if (retryable && "CLAIMED".equals(task.taskState) && task.dispatchNo < 3) {
            schedule(task, clock.instant().plusSeconds(10L * task.dispatchNo));
        } else {
            task.end("FAILED", "TITLE_CALL_FAILED", clock.instant());
        }
    }

    @Transactional(readOnly = true)
    public List<Due> due(int limit) {
        return em.createQuery("""
                SELECT t FROM QaTitleTaskEntity t WHERE t.recoverAt <= :now
                ORDER BY t.recoverAt, t.id
                """, QaTitleTaskEntity.class).setParameter("now", clock.instant())
                .setMaxResults(limit).getResultList().stream()
                .map(t -> new Due(t.id, t.callId, "SENDING".equals(t.taskState))).toList();
    }

    @Transactional
    public boolean recover(Due due, String completedOutput) {
        var task = lock(due.taskId());
        if (task == null || task.recoverAt == null || task.recoverAt.isAfter(clock.instant())
                || !java.util.Objects.equals(task.callId, due.callId())
                || due.sending() != "SENDING".equals(task.taskState)) {
            return false;
        }
        if (!due.sending()) {
            schedule(task, clock.instant());
        } else if (completedOutput == null) {
            task.end("FAILED", "TITLE_RESULT_UNKNOWN", clock.instant());
        } else {
            load(task).ifPresentOrElse(input -> publish(task, input, completedOutput),
                    () -> task.end("SKIPPED", null, clock.instant()));
        }
        return true;
    }

    private void publish(QaTitleTaskEntity task, QaSessionTitles.Input input, String raw) {
        if (QaSessionTitles.clean(raw).isEmpty()) {
            task.end("FAILED", "TITLE_INVALID", clock.instant());
            return;
        }
        boolean saved = titles.save(input, raw);
        task.end(saved ? "SUCCEEDED" : "SKIPPED", null, clock.instant());
    }

    private Optional<QaSessionTitles.Input> load(QaTitleTaskEntity task) {
        var generation = em.find(QaGenerationEntity.class, task.generationId);
        return titles.load(new QaSessionTitles.Request(generation.sessionId(),
                generation.id(), generation.answerVersionId()));
    }

    private void schedule(QaTitleTaskEntity task, Instant at) {
        task.schedule(at);
        outbox.dispatchTitleInTx(task.id, task.dispatchNo, at);
    }

    private QaTitleTaskEntity lock(UUID id) {
        return em.find(QaTitleTaskEntity.class, id, LockModeType.PESSIMISTIC_WRITE);
    }

    private static boolean owned(QaTitleTaskEntity task, Claim claim) {
        return task != null && task.endedAt == null && claim.callId().equals(task.callId);
    }
}
