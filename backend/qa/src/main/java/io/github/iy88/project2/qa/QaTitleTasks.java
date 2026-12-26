package io.github.iy88.project2.qa;

import io.github.iy88.project2.core.async.outbox.OutboxStore;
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
    private static final int MAX_DISPATCHES = 3;
    private static final long LIFETIME_SECONDS = 600;

    public record Claim(UUID taskId, UUID callId, UUID recoveryEpoch, QaSessionTitles.Input input) { }
    public record Due(UUID taskId, int dispatchNo, UUID callId, boolean sending) { }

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
        outbox.lockOpenEpoch().orElseThrow(() -> new IllegalStateException("Title dispatch is fenced"));
        var task = QaTitleTaskEntity.create(generationId, now);
        em.persist(task);
        outbox.dispatchTitleInTx(task.id, task.dispatchNo, now);
    }

    @Transactional
    public Optional<Claim> claim(UUID id, int dispatchNo, UUID recoveryEpoch) {
        var task = lock(id, recoveryEpoch);
        if (task == null || task.dispatchNo != dispatchNo || !"PENDING".equals(task.taskState)
                || outbox.titleDispatch(recoveryEpoch, id, dispatchNo).isEmpty()) {
            return Optional.empty();
        }
        var now = clock.instant();
        if (expired(task, now)) {
            return Optional.empty();
        }
        var input = load(task);
        if (input.isEmpty()) {
            task.end("SKIPPED", null, clock.instant());
            return Optional.empty();
        }
        task.claim(now);
        task.limitRecovery(deadline(task));
        return Optional.of(new Claim(task.id, task.callId, recoveryEpoch, input.get()));
    }

    @Transactional
    public void beforeSend(Claim claim) {
        var task = lock(claim.taskId(), claim.recoveryEpoch());
        Instant now = clock.instant();
        if (!owned(task, claim) || !"CLAIMED".equals(task.taskState) || !now.isBefore(task.recoverAt)
                || !titles.current(claim.input())) {
            throw new IllegalStateException("Title claim is no longer current");
        }
        task.taskState = "SENDING";
        task.recoverAt = now.plusSeconds(120);
        task.limitRecovery(deadline(task));
    }

    @Transactional
    public void finish(Claim claim, String raw) {
        var task = lock(claim.taskId(), claim.recoveryEpoch());
        if (owned(task, claim) && "SENDING".equals(task.taskState) && !expired(task, clock.instant())) {
            publish(task, claim.input(), raw);
        }
    }

    @Transactional
    public void fail(Claim claim, boolean retryable) {
        fail(claim, retryable, null);
    }

    @Transactional
    public void fail(Claim claim, boolean retryable, Instant retryAfter) {
        var task = lock(claim.taskId(), claim.recoveryEpoch());
        var now = clock.instant();
        if (!owned(task, claim) || expired(task, now)) {
            return;
        }
        if (!titles.current(claim.input())) {
            task.end("SKIPPED", null, clock.instant());
        } else if (retryable && "CLAIMED".equals(task.taskState)) {
            Instant backoff = now.plusSeconds(10L * task.dispatchNo);
            retry(task, now, retryAfter != null && retryAfter.isAfter(backoff) ? retryAfter : backoff);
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
                .map(t -> new Due(t.id, t.dispatchNo, t.callId, "SENDING".equals(t.taskState))).toList();
    }

    @Transactional
    public boolean recover(Due due, String completedOutput, UUID recoveryEpoch) {
        var task = lock(due.taskId(), recoveryEpoch);
        var now = clock.instant();
        if (!stillDue(task, due, now)) {
            return false;
        }
        if (expired(task, now)) {
            return true;
        }
        var dispatch = outbox.titleDispatch(recoveryEpoch, task.id, task.dispatchNo);
        if (due.sending()) {
            recoverSent(task, dispatch.isPresent() ? completedOutput : null, now);
        } else if ("PENDING".equals(task.taskState) && dispatch.filter(d -> awaitingDelivery(d, now)).isPresent()) {
            task.recoverAt = now.plusSeconds(60);
            task.limitRecovery(deadline(task));
        } else {
            retry(task, now, now);
        }
        return true;
    }

    private static boolean stillDue(QaTitleTaskEntity task, Due due, Instant now) {
        return task != null && task.dispatchNo == due.dispatchNo() && task.recoverAt != null
                && !task.recoverAt.isAfter(now) && java.util.Objects.equals(task.callId, due.callId())
                && due.sending() == "SENDING".equals(task.taskState);
    }

    private static boolean awaitingDelivery(OutboxStore.Dispatch dispatch, Instant now) {
        return "PENDING".equals(dispatch.publishState())
                || dispatch.confirmedAt() != null && dispatch.confirmedAt().plusSeconds(120).isAfter(now);
    }

    private void recoverSent(QaTitleTaskEntity task, String output, Instant now) {
        if (output == null) {
            task.end("FAILED", "TITLE_RESULT_UNKNOWN", now);
        } else {
            load(task).ifPresentOrElse(input -> publish(task, input, output),
                    () -> task.end("SKIPPED", null, now));
        }
    }

    private Instant deadline(QaTitleTaskEntity task) {
        return em.find(QaGenerationEntity.class, task.generationId).endedAt().plusSeconds(LIFETIME_SECONDS);
    }

    private boolean expired(QaTitleTaskEntity task, Instant now) {
        if (now.isBefore(deadline(task))) {
            return false;
        }
        task.end("FAILED", "TITLE_DEADLINE_EXCEEDED", now);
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

    private void retry(QaTitleTaskEntity task, Instant now, Instant at) {
        if (task.dispatchNo >= MAX_DISPATCHES || !at.isBefore(deadline(task))) {
            task.end("FAILED", "TITLE_RETRIES_EXHAUSTED", now);
            return;
        }
        task.schedule(at);
        task.limitRecovery(deadline(task));
        outbox.dispatchTitleInTx(task.id, task.dispatchNo, at);
    }

    private QaTitleTaskEntity lock(UUID id, UUID recoveryEpoch) {
        var task = em.find(QaTitleTaskEntity.class, id, LockModeType.PESSIMISTIC_WRITE);
        return outbox.lockOpenEpoch().filter(recoveryEpoch::equals).isPresent() ? task : null;
    }

    private static boolean owned(QaTitleTaskEntity task, Claim claim) {
        return task != null && task.endedAt == null && claim.callId().equals(task.callId);
    }
}
