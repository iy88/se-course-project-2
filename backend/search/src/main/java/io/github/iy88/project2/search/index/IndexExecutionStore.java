package io.github.iy88.project2.search.index;

import io.github.iy88.project2.contracts.course.PublicationPort;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** Conditional attempt writes and exact-scope state for the shared publication receipt port. */
public class IndexExecutionStore implements PublicationPort, ActiveScopeReader {
    private static final int MAX_ATTEMPTS = 4;
    private static final Set<String> ACTIVE = Set.of("PENDING", "RUNNING", "RETRY_WAIT");
    static final Duration STALE_RUNNING_AFTER = Duration.ofMinutes(15);
    static final Duration STALE_CLEANUP_AFTER = Duration.ofMinutes(15);
    private final JdbcTemplate jdbc;
    private final Clock clock;
    private final RuntimeStateStore runtime;
    private final IndexWakeSignal scheduler;
    private final ApplicationEventPublisher events;

    public IndexExecutionStore(JdbcTemplate jdbc, Clock clock, RuntimeStateStore runtime,
            IndexWakeSignal scheduler, ApplicationEventPublisher events) {
        this.jdbc = Objects.requireNonNull(jdbc);
        this.clock = Objects.requireNonNull(clock);
        this.runtime = Objects.requireNonNull(runtime);
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler");
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    @Transactional
    public void register(Intent intent) {
        Candidate candidate = intent.candidate();
        int inserted = jdbc.update("""
                INSERT INTO search_index_attempt
                (kind, subject_id, candidate_id, publication_epoch, attempt, input_digest,
                 expected_published_content_id, source_revision, file_set_fingerprint, status,
                 next_attempt_at, created_at, updated_at)
                SELECT ?, ?, ?, ?, 1, ?, ?, ?, ?, 'PENDING', ?, ?, ?
                WHERE NOT EXISTS (
                    SELECT 1 FROM search_scope_retirement retired
                    WHERE retired.kind = ? AND retired.subject_id = ?
                      AND retired.candidate_id = ? AND retired.publication_epoch = ?)
                ON CONFLICT (kind, subject_id, candidate_id, publication_epoch, attempt) DO NOTHING
                """, candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch(), candidate.inputDigest(), intent.expectedPublishedContentId(),
                intent.sourceRevision(), intent.fileSetFingerprint(), timestamp(clock.instant()),
                timestamp(clock.instant()), timestamp(clock.instant()), candidate.kind().name(),
                candidate.subjectId(), candidate.candidateId(), candidate.publicationEpoch());
        if (inserted > 0) {
            wakeAfterCommit();
        }
    }

    @Override
    @Transactional
    public ExecutionKey requestRetry(Candidate candidate, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("A retry idempotency key is required");
        }
        List<IndexAttempt> locked = jdbc.query("""
                SELECT * FROM search_index_attempt
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                ORDER BY attempt DESC LIMIT 1 FOR UPDATE
                """, IndexExecutionStore::map, candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch());
        if (locked.isEmpty()) {
            throw new IllegalStateException("No index intent exists for the retry");
        }
        if (isRetired(candidate)) {
            throw new IllegalStateException("A retired index candidate cannot be retried");
        }
        IndexAttempt current = locked.getFirst();
        if (!current.inputDigest().equals(candidate.inputDigest())) {
            throw new IllegalStateException("A retry key cannot be reused for another candidate");
        }
        boolean active = ACTIVE.contains(current.status());
        long accepted = active ? current.attempt() : current.attempt() + 1;
        // Key ownership is settled before any attempt advances. The key is globally unique, so the
        // contender that lost the insert re-reads it instead of opening a second active execution.
        if (insertRetryKey(idempotencyKey, candidate, accepted) == 1) {
            if (!active) {
                insertAttempt(current, accepted, "PENDING", clock.instant());
            }
            wakeAfterCommit();
            return new ExecutionKey(current.candidate(), accepted);
        }
        return recordedRetry(idempotencyKey).filter(key -> sameIdentity(key.candidate(), candidate))
                .orElseThrow(() -> new IllegalStateException("A retry key cannot be reused for another candidate"));
    }

    private boolean isRetired(Candidate candidate) {
        Integer count = jdbc.queryForObject("""
                SELECT count(*) FROM search_scope_retirement
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                """, Integer.class, candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch());
        return count != null && count > 0;
    }

    private static boolean sameIdentity(Candidate left, Candidate right) {
        return left.kind() == right.kind() && left.subjectId().equals(right.subjectId())
                && left.candidateId().equals(right.candidateId())
                && left.publicationEpoch() == right.publicationEpoch();
    }

    private int insertRetryKey(String idempotencyKey, Candidate candidate, long attempt) {
        return jdbc.update("""
                INSERT INTO search_index_retry
                (idempotency_key, kind, subject_id, candidate_id, publication_epoch, attempt)
                VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (idempotency_key) DO NOTHING
                """, idempotencyKey, candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch(), attempt);
    }

    /** Reads the execution a key was accepted for, with the input digest of its recorded attempt. */
    private Optional<ExecutionKey> recordedRetry(String idempotencyKey) {
        return jdbc.query("""
                SELECT retry.kind, retry.subject_id, retry.candidate_id, retry.publication_epoch,
                       retry.attempt, attempt.input_digest
                FROM search_index_retry retry JOIN search_index_attempt attempt
                  ON attempt.kind = retry.kind AND attempt.subject_id = retry.subject_id
                 AND attempt.candidate_id = retry.candidate_id
                 AND attempt.publication_epoch = retry.publication_epoch AND attempt.attempt = retry.attempt
                WHERE retry.idempotency_key = ?
                """, (row, index) -> new ExecutionKey(new Candidate(PublicationPort.Kind.valueOf(row.getString("kind")),
                row.getObject("subject_id", UUID.class), row.getObject("candidate_id", UUID.class),
                row.getLong("publication_epoch"), row.getString("input_digest")), row.getLong("attempt")),
                idempotencyKey).stream().findFirst();
    }

    @Override
    @Transactional
    public Optional<Receipt> lockCurrentReceipt(ExecutionKey expected) {
        List<IndexAttempt> attempts = lockAttempts(expected.candidate());
        if (attempts.isEmpty()) {
            return Optional.empty();
        }
        IndexAttempt latest = attempts.getFirst();
        // The receipt binds the whole candidate identity: an attempt that drifted belongs to another
        // execution, and the latest input digest must still match the candidate.
        if (latest.attempt() != expected.attempt()) {
            return Optional.empty();
        }
        return replayableReceipt(latest, expected.candidate());
    }

    @Override
    @Transactional
    public Optional<Receipt> lockLatestReceipt(Candidate candidate) {
        List<IndexAttempt> attempts = lockAttempts(candidate);
        if (attempts.isEmpty()) {
            return Optional.empty();
        }
        return replayableReceipt(attempts.getFirst(), candidate);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Receipt> latestReceipt(Candidate candidate) {
        List<IndexAttempt> attempts = jdbc.query("""
                SELECT * FROM search_index_attempt
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                ORDER BY attempt DESC LIMIT 1
                """, IndexExecutionStore::map, candidate.kind().name(), candidate.subjectId(),
                candidate.candidateId(), candidate.publicationEpoch());
        if (attempts.isEmpty()) {
            return Optional.empty();
        }
        return replayableReceipt(attempts.getFirst(), candidate);
    }

    private Optional<Receipt> replayableReceipt(IndexAttempt latest, Candidate candidate) {
        if (!latest.inputDigest().equals(candidate.inputDigest())) {
            return Optional.empty();
        }
        // A retired candidate can replay only the terminal SUPERSEDED receipt; an expired verification
        // stays inaccessible.
        if (isRetired(candidate) && !Outcome.SUPERSEDED.name().equals(latest.outcome())) {
            return Optional.empty();
        }
        return receipt(latest);
    }

    private List<IndexAttempt> lockAttempts(Candidate candidate) {
        return jdbc.query("""
                SELECT * FROM search_index_attempt
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                ORDER BY attempt DESC FOR UPDATE
                """, IndexExecutionStore::map, candidate.kind().name(), candidate.subjectId(),
                candidate.candidateId(), candidate.publicationEpoch());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void visibilityChanged() {
        // The caller owns the business transaction; this update commits or rolls back with it.
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Visibility changes require the surrounding transaction");
        }
        int updated = jdbc.update(
                "UPDATE public.search_index_revision SET revision = revision + 1 WHERE singleton");
        if (updated != 1) {
            throw new IllegalStateException("The search index revision row is missing");
        }
    }

    @Override
    @Transactional
    public void retire(RetiredScope retired) {
        Candidate candidate = retired.candidate();
        String scope = retired.scope();
        if (candidate == null || candidate.kind() == null || candidate.subjectId() == null
                || candidate.candidateId() == null || scope == null || scope.isBlank()) {
            throw new IllegalArgumentException("A retirement requires an exact scope and candidate identity");
        }
        List<IndexAttempt> locked = lockAttempts(candidate);
        IndexAttempt matched = locked.stream().filter(attempt -> scope.equals(attempt.indexScope()))
                .findFirst().orElseThrow(() -> new IllegalArgumentException(
                        "Retirement does not match an exact index attempt"));
        if (!matched.inputDigest().equals(candidate.inputDigest())) {
            throw new IllegalArgumentException("Retirement input digest differs from the indexed candidate");
        }
        Instant now = clock.instant();
        int changed = jdbc.update("""
                INSERT INTO search_scope_retirement
                (index_scope, kind, subject_id, candidate_id, publication_epoch, retired_at)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (index_scope) DO NOTHING
                """, scope, candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch(), timestamp(now));
        ScopeIdentity recorded = jdbc.query("""
                SELECT kind, subject_id, candidate_id, publication_epoch
                FROM search_scope_retirement WHERE index_scope = ?
                """, (row, index) -> new ScopeIdentity(PublicationPort.Kind.valueOf(row.getString("kind")),
                row.getObject("subject_id", UUID.class), row.getObject("candidate_id", UUID.class),
                row.getLong("publication_epoch")), scope).stream().findFirst().orElseThrow();
        if (!recorded.matches(candidate)) {
            throw new IllegalArgumentException("Retirement identity differs from the recorded scope");
        }
        changed += insertCleanup(candidate, scope, now);
        ScopeIdentity cleanup = jdbc.query("""
                SELECT kind, subject_id, candidate_id, publication_epoch
                FROM search_index_cleanup WHERE index_scope = ?
                """, (row, index) -> new ScopeIdentity(PublicationPort.Kind.valueOf(row.getString("kind")),
                row.getObject("subject_id", UUID.class), row.getObject("candidate_id", UUID.class),
                row.getLong("publication_epoch")), scope).stream().findFirst().orElseThrow();
        if (!cleanup.matches(candidate)) {
            throw new IllegalArgumentException("Cleanup identity differs from the retired scope");
        }
        // Replaying retirement must not reopen a failed cleanup, pull its retry forward, or refresh
        // the lease timestamp of a running cleanup.
        changed += jdbc.update("""
                DELETE FROM search_active_scope WHERE index_scope = ? AND subject_kind = ? AND subject_id = ?
                  AND candidate_id = ? AND publication_epoch = ?
                """, scope, candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch());
        // A retired candidate must not start or keep waiting for another automatic attempt.
        List<Long> superseded = jdbc.queryForList("""
                UPDATE search_index_attempt
                SET status = 'SUPERSEDED', outcome = 'SUPERSEDED', failure_code = 'INDEX_SCOPE_RETIRED',
                    finished_at = ?, updated_at = ?
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ?
                  AND status IN ('PENDING', 'RETRY_WAIT')
                RETURNING attempt
                """, Long.class, timestamp(now), timestamp(now), candidate.kind().name(),
                candidate.subjectId(), candidate.candidateId(), candidate.publicationEpoch());
        if (!superseded.isEmpty()) {
            // The first lock query may have waited for a retry that inserted a newer attempt.
            IndexAttempt latest = lockAttempts(candidate).getFirst();
            if (superseded.contains(latest.attempt())) {
                publishReceiptAfterCommit(latest.candidate());
            }
        }
        if (changed > 0 || !superseded.isEmpty()) {
            wakeAfterCommit();
        }
    }

    @Transactional
    public Optional<Claim> claimDue() {
        // A claim is taken only while the recovery gate is open and remembers the recovery epoch it was
        // taken under. The gate is read in the same transaction as the claim.
        Optional<AsyncRuntimeState> state = openState();
        if (state.isEmpty()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        List<IndexAttempt> due = jdbc.query("""
                SELECT * FROM search_index_attempt a
                WHERE (
                    (a.status IN ('PENDING', 'RETRY_WAIT') AND a.next_attempt_at <= ?
                     AND NOT EXISTS (SELECT 1 FROM search_scope_retirement retired
                                     WHERE retired.kind = a.kind AND retired.subject_id = a.subject_id
                                       AND retired.candidate_id = a.candidate_id
                                       AND retired.publication_epoch = a.publication_epoch))
                    OR (a.status = 'RUNNING' AND a.updated_at <= ?)
                )
                  AND NOT EXISTS (SELECT 1 FROM search_index_attempt later
                                  WHERE later.kind = a.kind AND later.subject_id = a.subject_id
                                    AND later.candidate_id = a.candidate_id
                                    AND later.publication_epoch = a.publication_epoch
                                    AND later.attempt > a.attempt)
                ORDER BY CASE WHEN a.status = 'RUNNING' THEN a.updated_at ELSE a.next_attempt_at END, a.created_at
                LIMIT 1 FOR UPDATE SKIP LOCKED
                """, IndexExecutionStore::map, timestamp(now), timestamp(now.minus(STALE_RUNNING_AFTER)));
        if (due.isEmpty()) {
            return Optional.empty();
        }
        IndexAttempt selected = due.getFirst();
        boolean interrupted = "RUNNING".equals(selected.status());
        if (selected.indexScope() != null) {
            enqueueCleanup(selected, selected.indexScope());
        }
        if (interrupted && isRetired(selected.candidate())) {
            supersede(selected, "RUNNING", "INDEX_EXECUTION_INTERRUPTED");
            return Optional.empty();
        }
        UUID recoveryEpoch = state.get().recoveryEpoch();
        if (interrupted || "RETRY_WAIT".equals(selected.status())) {
            return reclaimInterrupted(selected, now).map(attempt -> new Claim(attempt, recoveryEpoch));
        }
        jdbc.update("""
                UPDATE search_index_attempt SET status = 'RUNNING', started_at = ?, updated_at = ?
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ? AND attempt = ?
                """, timestamp(now), timestamp(now), selected.kind().name(),
                selected.subjectId(), selected.candidateId(), selected.publicationEpoch(), selected.attempt());
        return find(selected.kind(), selected.subjectId(), selected.candidateId(), selected.publicationEpoch(),
                selected.attempt()).map(attempt -> new Claim(attempt, recoveryEpoch));
    }

    private Optional<IndexAttempt> reclaimInterrupted(IndexAttempt selected, Instant now) {
        if (selected.attempt() >= MAX_ATTEMPTS) {
            int updated = terminal(selected, selected.status(), "FAILED", "RETRIES_EXHAUSTED",
                    "INDEX_EXECUTION_INTERRUPTED");
            if (updated > 0) {
                publishReceiptAfterCommit(selected.candidate());
            }
            return Optional.empty();
        }
        long attempt = selected.attempt() + 1;
        insertAttempt(selected, attempt, "RUNNING", now);
        supersede(selected, selected.status(), "INDEX_EXECUTION_INTERRUPTED");
        return find(selected.kind(), selected.subjectId(), selected.candidateId(),
                selected.publicationEpoch(), attempt);
    }

    private Optional<AsyncRuntimeState> openState() {
        return runtime.current().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN);
    }

    /**
     * True while the recovery gate is open and the recovery epoch is still the one the execution was
     * claimed under. Ordinary write-backs compare the current recovery epoch this way.
     */
    @Transactional(readOnly = true)
    public boolean isCurrentRecovery(UUID recoveryEpoch) {
        return openState().map(state -> state.recoveryEpoch().equals(recoveryEpoch)).orElse(false);
    }

    @Transactional
    public boolean renewAttempt(Claim claim) {
        return touchAttempt(claim, null);
    }

    @Transactional
    public boolean beginProjection(Claim claim, String scope) {
        return touchAttempt(claim, Objects.requireNonNull(scope, "scope"));
    }

    /** A saved batch is reusable across attempts, so its write must be fenced by the current attempt. */
    @Transactional
    public boolean saveBatch(Claim claim, Runnable save) {
        if (!touchAttempt(claim, null)) {
            return false;
        }
        save.run();
        return true;
    }

    private boolean touchAttempt(Claim claim, String scope) {
        if (!ownsRecovery(claim.recoveryEpoch())) {
            return false;
        }
        IndexAttempt attempt = claim.attempt();
        Instant now = clock.instant();
        return jdbc.update("""
                UPDATE search_index_attempt current
                SET updated_at = ?, index_scope = COALESCE(?, current.index_scope)
                WHERE current.kind = ? AND current.subject_id = ? AND current.candidate_id = ?
                  AND current.publication_epoch = ? AND current.attempt = ?
                  AND current.status = 'RUNNING' AND current.updated_at > ?
                  AND NOT EXISTS (
                      SELECT 1 FROM search_scope_retirement retired
                      WHERE retired.kind = current.kind AND retired.subject_id = current.subject_id
                        AND retired.candidate_id = current.candidate_id
                        AND retired.publication_epoch = current.publication_epoch)
                """, timestamp(now), scope, attempt.kind().name(), attempt.subjectId(),
                attempt.candidateId(), attempt.publicationEpoch(), attempt.attempt(),
                timestamp(now.minus(STALE_RUNNING_AFTER))) == 1;
    }

    private boolean ownsRecovery(UUID recoveryEpoch) {
        return runtime.lockCurrent().filter(state -> state.gateState() == AsyncRuntimeState.GateState.OPEN)
                .map(state -> state.recoveryEpoch().equals(recoveryEpoch)).orElse(false);
    }

    private void supersede(IndexAttempt attempt, String expectedStatus, String failureCode) {
        terminal(attempt, expectedStatus, "SUPERSEDED", "SUPERSEDED", failureCode);
    }

    private void insertAttempt(IndexAttempt source, long attempt, String status, Instant startedAt) {
        jdbc.update("""
                INSERT INTO search_index_attempt
                (kind, subject_id, candidate_id, publication_epoch, attempt, input_digest,
                 expected_published_content_id, source_revision, file_set_fingerprint, status,
                 next_attempt_at, started_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (kind, subject_id, candidate_id, publication_epoch, attempt) DO NOTHING
                """, source.kind().name(), source.subjectId(), source.candidateId(), source.publicationEpoch(),
                attempt, source.inputDigest(), source.expectedPublishedContentId(), source.sourceRevision(),
                source.fileSetFingerprint(), status, timestamp(startedAt),
                "RUNNING".equals(status) ? timestamp(startedAt) : null,
                timestamp(clock.instant()), timestamp(clock.instant()));
    }

    private Optional<IndexAttempt> find(PublicationPort.Kind kind, UUID subjectId, UUID candidateId, long epoch,
            long attempt) {
        return jdbc.query("""
                SELECT * FROM search_index_attempt
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ? AND attempt = ?
                """, IndexExecutionStore::map, kind.name(), subjectId, candidateId, epoch, attempt).stream().findFirst();
    }

    @Transactional
    public boolean markVerified(Claim claim, Verification verification, int actualCount) {
        IndexAttempt attempt = claim.attempt();
        if (!ownsRecovery(claim.recoveryEpoch())) {
            return false;
        }
        int updated = jdbc.update("""
                UPDATE search_index_attempt current
                SET status = 'VERIFIED', outcome = 'VERIFIED', model_generation = ?, vector_dimensions = ?,
                    index_scope = ?, expected_document_count = ?, actual_document_count = ?,
                    verification_digest = ?, projection_rules = ?, finished_at = ?, updated_at = ?
                WHERE current.kind = ? AND current.subject_id = ? AND current.candidate_id = ?
                  AND current.publication_epoch = ? AND current.attempt = ?
                  AND current.status = 'RUNNING' AND current.updated_at > ?
                  AND NOT EXISTS (
                      SELECT 1 FROM search_scope_retirement retired
                      WHERE retired.kind = current.kind AND retired.subject_id = current.subject_id
                        AND retired.candidate_id = current.candidate_id
                        AND retired.publication_epoch = current.publication_epoch)
                """, verification.modelGeneration(), verification.vectorDimensions(), verification.indexScope(),
                verification.expectedDocumentCount(), actualCount, verification.verificationDigest(),
                IndexDocumentBuilder.RULES_VERSION,
                timestamp(clock.instant()), timestamp(clock.instant()), attempt.kind().name(),
                attempt.subjectId(), attempt.candidateId(), attempt.publicationEpoch(), attempt.attempt(),
                timestamp(clock.instant().minus(STALE_RUNNING_AFTER)));
        if (updated == 0) {
            return false;
        }
        jdbc.update("""
                INSERT INTO search_active_scope
                (subject_kind, subject_id, candidate_id, publication_epoch, attempt, model_generation,
                 vector_dimensions, index_scope, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (subject_kind, subject_id) DO UPDATE
                SET candidate_id = EXCLUDED.candidate_id, publication_epoch = EXCLUDED.publication_epoch,
                    attempt = EXCLUDED.attempt, model_generation = EXCLUDED.model_generation,
                    vector_dimensions = EXCLUDED.vector_dimensions, index_scope = EXCLUDED.index_scope,
                    updated_at = EXCLUDED.updated_at
                WHERE EXCLUDED.publication_epoch > search_active_scope.publication_epoch
                   OR (EXCLUDED.publication_epoch = search_active_scope.publication_epoch
                       AND EXCLUDED.attempt >= search_active_scope.attempt)
                """, attempt.kind().name(), attempt.subjectId(), attempt.candidateId(),
                attempt.publicationEpoch(), attempt.attempt(), verification.modelGeneration(),
                verification.vectorDimensions(), verification.indexScope(), timestamp(clock.instant()));
        publishReceiptAfterCommit(attempt.candidate());
        return true;
    }

    @Transactional
    public void markRetryable(Claim claim, String failureCode, Duration delay) {
        IndexAttempt attempt = claim.attempt();
        if (!ownsRecovery(claim.recoveryEpoch())) {
            return;
        }
        Instant now = clock.instant();
        Instant next = now.plus(delay);
        int updated = jdbc.update("""
                UPDATE search_index_attempt
                SET status = 'RETRY_WAIT', outcome = 'RETRYABLE_FAILURE', failure_code = ?,
                    next_attempt_at = ?, finished_at = ?, updated_at = ?
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ? AND attempt = ?
                  AND status = 'RUNNING' AND updated_at > ?
                """, failureCode, timestamp(next), timestamp(now),
                timestamp(now), attempt.kind().name(), attempt.subjectId(), attempt.candidateId(),
                attempt.publicationEpoch(), attempt.attempt(), timestamp(now.minus(STALE_RUNNING_AFTER)));
        if (updated > 0) {
            // Q-03 keeps domain receipt wakeups terminal-only; retryable failures are resumed by the
            // deadline wake scheduled at next_attempt_at.
            wakeAtAfterCommit(next);
        }
    }

    @Transactional
    public void markExhausted(Claim claim, String failureCode) {
        finishClaim(claim, "FAILED", "RETRIES_EXHAUSTED", failureCode);
    }

    @Transactional
    public void markSuperseded(Claim claim, String failureCode) {
        finishClaim(claim, "SUPERSEDED", "SUPERSEDED", failureCode);
    }

    private void finishClaim(Claim claim, String status, String outcome, String failureCode) {
        IndexAttempt attempt = claim.attempt();
        if (touchAttempt(claim, null) && terminal(attempt, "RUNNING", status, outcome, failureCode) > 0) {
            publishReceiptAfterCommit(attempt.candidate());
        }
    }

    private int terminal(IndexAttempt attempt, String expectedStatus, String status, String outcome,
            String failureCode) {
        return jdbc.update("""
                UPDATE search_index_attempt
                SET status = ?, outcome = ?, failure_code = ?, finished_at = ?, updated_at = ?
                WHERE kind = ? AND subject_id = ? AND candidate_id = ? AND publication_epoch = ? AND attempt = ?
                  AND status = ?
                """, status, outcome, failureCode, timestamp(clock.instant()), timestamp(clock.instant()),
                attempt.kind().name(), attempt.subjectId(), attempt.candidateId(), attempt.publicationEpoch(),
                attempt.attempt(), expectedStatus);
    }

    @Transactional(readOnly = true)
    public Map<UUID, String> activeScopes(PublicationPort.Kind kind, Collection<UUID> subjectIds) {
        return activeScopeDetails(kind, subjectIds).entrySet().stream()
                .collect(java.util.stream.Collectors.toMap(Map.Entry::getKey, entry -> entry.getValue().indexScope()));
    }

    @Transactional(readOnly = true)
    public Map<UUID, ActiveScope> activeScopeDetails(PublicationPort.Kind kind, Collection<UUID> subjectIds) {
        if (subjectIds.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(subjectIds.size(), "?"));
        List<Object> arguments = new java.util.ArrayList<>();
        arguments.add(kind.name());
        arguments.addAll(subjectIds);
        Map<UUID, ActiveScope> scopes = new HashMap<>();
        jdbc.query("SELECT subject_id, candidate_id, publication_epoch, attempt, model_generation, "
                + "vector_dimensions, index_scope FROM search_active_scope "
                + "WHERE subject_kind = ? AND subject_id IN (" + placeholders + ")",
                row -> {
                    scopes.put(row.getObject("subject_id", UUID.class), new ActiveScope(
                            row.getObject("candidate_id", UUID.class), row.getLong("publication_epoch"),
                            row.getLong("attempt"), row.getString("model_generation"),
                            row.getInt("vector_dimensions"), row.getString("index_scope")));
                }, arguments.toArray());
        return scopes;
    }

    /** Current committed revision of the searchable index, advanced by visibility changes. */
    @Transactional(readOnly = true)
    public long indexRevision() {
        Long revision = jdbc.queryForObject(
                "SELECT revision FROM public.search_index_revision WHERE singleton", Long.class);
        if (revision == null) {
            throw new IllegalStateException("The search index revision row is missing");
        }
        return revision;
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, ActiveScope> verifiedScopes(PublicationPort.Kind kind,
            Map<UUID, ExpectedScope> expected) {
        if (expected.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",",
                java.util.Collections.nCopies(expected.size(), "(?, ?, ?)"));
        List<Object> arguments = new java.util.ArrayList<>();
        arguments.add(kind.name());
        for (Map.Entry<UUID, ExpectedScope> entry : expected.entrySet()) {
            arguments.add(entry.getKey());
            arguments.add(entry.getValue().candidateId());
            arguments.add(entry.getValue().publicationEpoch());
        }
        Map<UUID, ActiveScope> scopes = new java.util.LinkedHashMap<>();
        jdbc.query("SELECT subject_id, candidate_id, publication_epoch, attempt, "
                + "COALESCE(projection_generation, model_generation) AS model_generation, "
                + "COALESCE(projection_dimensions, vector_dimensions) AS vector_dimensions, "
                + "index_scope FROM search_index_attempt "
                + "WHERE kind = ? AND status = 'VERIFIED' "
                + "AND NOT EXISTS (SELECT 1 FROM search_scope_retirement retired "
                + "WHERE retired.index_scope = search_index_attempt.index_scope) "
                + "AND (subject_id, candidate_id, publication_epoch) IN (" + placeholders + ") "
                + "ORDER BY subject_id, attempt DESC",
                row -> {
                    UUID subject = row.getObject("subject_id", UUID.class);
                    scopes.putIfAbsent(subject, new ActiveScope(
                            row.getObject("candidate_id", UUID.class), row.getLong("publication_epoch"),
                            row.getLong("attempt"), row.getString("model_generation"),
                            row.getInt("vector_dimensions"), row.getString("index_scope")));
                }, arguments.toArray());
        return scopes;
    }

    @Transactional
    public void enqueueCleanup(IndexAttempt attempt, String scope) {
        if (insertCleanup(attempt.candidate(), scope, clock.instant()) > 0) {
            wakeAfterCommit();
        }
    }

    private int insertCleanup(Candidate candidate, String scope, Instant now) {
        return jdbc.update("""
                INSERT INTO search_index_cleanup
                (index_scope, kind, subject_id, candidate_id, publication_epoch, status,
                 cleanup_attempt, next_attempt_at)
                VALUES (?, ?, ?, ?, ?, 'PENDING', 1, ?)
                ON CONFLICT (index_scope) DO NOTHING
                """, scope, candidate.kind().name(), candidate.subjectId(), candidate.candidateId(),
                candidate.publicationEpoch(), timestamp(now));
    }

    /**
     * An in-flight write can finish after a replacement worker cleaned its abandoned scope.
     * A further pass is safe because every execution has a different scope.
     */
    @Transactional
    public void cleanUpLateProjection(Claim claim, String scope) {
        if (!ownsRecovery(claim.recoveryEpoch())) {
            return;
        }
        enqueueCleanup(claim.attempt(), scope);
        Instant now = clock.instant();
        int reset = jdbc.update("""
                UPDATE search_index_cleanup
                SET status = 'PENDING', next_attempt_at = ?, updated_at = ?, failure_code = NULL
                WHERE index_scope = ? AND status IN ('RUNNING', 'DONE')
                """, timestamp(now), timestamp(now), scope);
        if (reset > 0) {
            wakeAfterCommit();
        }
    }

    @Transactional
    public Optional<Cleanup> claimCleanup() {
        // A cleanup deletes projection documents, so it is claimed only under an open recovery gate.
        Optional<AsyncRuntimeState> state = openState();
        if (state.isEmpty()) {
            return Optional.empty();
        }
        Instant now = clock.instant();
        List<Cleanup> claimed = jdbc.query("""
                WITH candidate AS (
                    SELECT index_scope
                    FROM search_index_cleanup
                    WHERE (status IN ('PENDING', 'FAILED') AND next_attempt_at <= ?)
                       OR (status = 'RUNNING' AND updated_at <= ?)
                    ORDER BY COALESCE(next_attempt_at, updated_at), created_at
                    LIMIT 1 FOR UPDATE SKIP LOCKED
                )
                UPDATE search_index_cleanup cleanup
                SET status = 'RUNNING', cleanup_attempt = cleanup.cleanup_attempt + 1,
                    updated_at = ?, next_attempt_at = NULL
                FROM candidate
                WHERE cleanup.index_scope = candidate.index_scope
                RETURNING cleanup.index_scope, cleanup.kind, cleanup.subject_id, cleanup.candidate_id,
                          cleanup.publication_epoch, cleanup.cleanup_attempt
                """, (row, index) -> new Cleanup(row.getString("index_scope"),
                PublicationPort.Kind.valueOf(row.getString("kind")),
                row.getObject("subject_id", UUID.class), row.getObject("candidate_id", UUID.class),
                row.getLong("publication_epoch"), row.getLong("cleanup_attempt"), state.get().recoveryEpoch()),
                timestamp(now), timestamp(now.minus(STALE_CLEANUP_AFTER)), timestamp(now));
        return claimed.stream().findFirst();
    }

    @Transactional
    public boolean renewCleanup(Cleanup cleanup) {
        if (!ownsRecovery(cleanup.recoveryEpoch())) {
            return false;
        }
        Instant now = clock.instant();
        return jdbc.update("""
                UPDATE search_index_cleanup SET updated_at = ?
                WHERE index_scope = ? AND cleanup_attempt = ? AND status = 'RUNNING'
                  AND updated_at > ?
                """, timestamp(now), cleanup.scope(), cleanup.cleanupAttempt(),
                timestamp(now.minus(STALE_CLEANUP_AFTER))) == 1;
    }

    @Transactional(readOnly = true)
    public boolean cleanupStillSafe(Cleanup cleanup) {
        // A builder may still be copying this scope from an earlier inventory.
        if (!Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT pg_try_advisory_xact_lock_shared(hashtext('search_generation_build'))", Boolean.class))) {
            return false;
        }
        Integer running = jdbc.queryForObject("""
                SELECT count(*) FROM search_index_attempt
                WHERE index_scope = ? AND status = 'RUNNING'
                """, Integer.class, cleanup.scope());
        if (running != null && running > 0) {
            return false;
        }
        // The latest verified attempt and an exact retirement decide whether an old scope is recallable.
        Integer active = jdbc.queryForObject("""
                SELECT count(*) FROM search_index_attempt attempt
                WHERE attempt.index_scope = ? AND attempt.status = 'VERIFIED'
                  AND attempt.attempt = (
                      SELECT max(latest.attempt) FROM search_index_attempt latest
                      WHERE latest.kind = attempt.kind AND latest.subject_id = attempt.subject_id
                        AND latest.candidate_id = attempt.candidate_id
                        AND latest.publication_epoch = attempt.publication_epoch
                        AND latest.status = 'VERIFIED')
                  AND NOT EXISTS (
                      SELECT 1 FROM search_scope_retirement retired
                      WHERE retired.kind = attempt.kind AND retired.subject_id = attempt.subject_id
                        AND retired.candidate_id = attempt.candidate_id
                        AND retired.publication_epoch = attempt.publication_epoch)
                """, Integer.class, cleanup.scope());
        return active == null || active == 0;
    }

    @Transactional
    public void finishCleanup(Cleanup cleanup, boolean success, String failureCode) {
        if (!ownsRecovery(cleanup.recoveryEpoch())) {
            return;
        }
        Instant now = clock.instant();
        Instant next = success ? null : now.plusSeconds(30);
        int updated = jdbc.update("""
                UPDATE search_index_cleanup
                SET status = ?, failure_code = ?, next_attempt_at = ?, updated_at = ?
                WHERE index_scope = ? AND cleanup_attempt = ? AND status = 'RUNNING'
                  AND updated_at > ?
                """, success ? "DONE" : "FAILED", failureCode,
                next == null ? null : timestamp(next), timestamp(now),
                cleanup.scope(), cleanup.cleanupAttempt(), timestamp(now.minus(STALE_CLEANUP_AFTER)));
        if (updated > 0 && next != null) {
            wakeAtAfterCommit(next);
        }
    }

    /** Earliest persisted attempt or cleanup deadline strictly after the supplied cutoff. */
    @Transactional(readOnly = true)
    public Optional<Instant> nextDueAt(Instant cutoff) {
        Objects.requireNonNull(cutoff, "cutoff");
        double staleSeconds = STALE_RUNNING_AFTER.toSeconds();
        return jdbc.query("""
                SELECT due_at FROM (
                    SELECT a.next_attempt_at AS due_at
                    FROM public.search_index_attempt a
                    WHERE a.status IN ('PENDING', 'RETRY_WAIT') AND a.next_attempt_at IS NOT NULL
                      AND NOT EXISTS (SELECT 1 FROM public.search_scope_retirement retired
                                      WHERE retired.kind = a.kind AND retired.subject_id = a.subject_id
                                        AND retired.candidate_id = a.candidate_id
                                        AND retired.publication_epoch = a.publication_epoch)
                      AND NOT EXISTS (SELECT 1 FROM public.search_index_attempt later
                                      WHERE later.kind = a.kind AND later.subject_id = a.subject_id
                                        AND later.candidate_id = a.candidate_id
                                        AND later.publication_epoch = a.publication_epoch
                                        AND later.attempt > a.attempt)
                    UNION ALL
                    SELECT a.updated_at + (CAST(? AS double precision) * interval '1 second')
                    FROM public.search_index_attempt a
                    WHERE a.status = 'RUNNING'
                      AND NOT EXISTS (SELECT 1 FROM public.search_index_attempt later
                                      WHERE later.kind = a.kind AND later.subject_id = a.subject_id
                                        AND later.candidate_id = a.candidate_id
                                        AND later.publication_epoch = a.publication_epoch
                                        AND later.attempt > a.attempt)
                    UNION ALL
                    SELECT c.next_attempt_at
                    FROM public.search_index_cleanup c
                    WHERE c.status IN ('PENDING', 'FAILED') AND c.next_attempt_at IS NOT NULL
                    UNION ALL
                    SELECT c.updated_at + (CAST(? AS double precision) * interval '1 second')
                    FROM public.search_index_cleanup c
                    WHERE c.status = 'RUNNING'
                ) due
                WHERE due_at > ?
                ORDER BY due_at ASC
                LIMIT 1
                """, (row, index) -> row.getTimestamp(1).toInstant(), staleSeconds,
                (double) STALE_CLEANUP_AFTER.toSeconds(), timestamp(cutoff)).stream().findFirst();
    }

    private void wakeAfterCommit() {
        IndexPostCommit.run("index wake", scheduler::wake);
    }

    private void wakeAtAfterCommit(Instant dueAt) {
        IndexPostCommit.run("index wake schedule", () -> scheduler.wakeAt(dueAt));
    }

    private void publishReceiptAfterCommit(Candidate candidate) {
        var event = new PublicationPort.ReceiptAvailable(candidate);
        IndexPostCommit.run("receipt event", () -> events.publishEvent(event));
    }

    private Optional<Receipt> receipt(IndexAttempt attempt) {
        if (attempt.status() == null || !attempt.status().equals("VERIFIED")) {
            if (attempt.outcome() != null) {
                Outcome outcome = Outcome.valueOf(attempt.outcome());
                return Optional.of(new Receipt(attempt.key(), outcome, null,
                        attempt.failureCode() == null ? "INDEX_NOT_VERIFIED" : attempt.failureCode()));
            }
            return Optional.empty();
        }
        Verification verification = new Verification(attempt.modelGeneration(), attempt.vectorDimensions(),
                attempt.indexScope(), attempt.expectedDocumentCount(), attempt.actualDocumentCount(),
                attempt.verificationDigest());
        return Optional.of(new Receipt(attempt.key(), Outcome.VERIFIED, verification, null));
    }

    static IndexAttempt map(ResultSet row, int index) throws SQLException {
        // Generation, dimensions, document count and digest describe the current projection of the attempt.
        String projection = row.getString("projection_generation");
        String projectionDigest = row.getString("projection_digest");
        Integer projectionDocuments = nullableInteger(row, "projection_document_count");
        return new IndexAttempt(PublicationPort.Kind.valueOf(row.getString("kind")),
                row.getObject("subject_id", UUID.class), row.getObject("candidate_id", UUID.class),
                row.getLong("publication_epoch"), row.getLong("attempt"), row.getString("input_digest"),
                row.getObject("expected_published_content_id", UUID.class), nullableLong(row, "source_revision"),
                row.getString("file_set_fingerprint"), row.getString("status"),
                projection == null ? row.getString("model_generation") : projection,
                row.getString("index_scope"),
                nullableInteger(row, projection == null ? "vector_dimensions" : "projection_dimensions"),
                projected(row, projectionDocuments, "expected_document_count"),
                projected(row, projectionDocuments, "actual_document_count"),
                projectionDigest == null ? row.getString("verification_digest") : projectionDigest,
                row.getString("projection_rules"), row.getString("outcome"), row.getString("failure_code"));
    }

    /** A re-projected scope keeps the documents of its current projection; others use the execution's. */
    private static Integer projected(ResultSet row, Integer reprojected, String executionColumn)
            throws SQLException {
        return reprojected == null ? nullableInteger(row, executionColumn) : reprojected;
    }

    private static Long nullableLong(ResultSet row, String column) throws SQLException {
        long value = row.getLong(column);
        return row.wasNull() ? null : value;
    }

    private static Integer nullableInteger(ResultSet row, String column) throws SQLException {
        int value = row.getInt(column);
        return row.wasNull() ? null : value;
    }

    private static java.sql.Timestamp timestamp(Instant instant) {
        return java.sql.Timestamp.from(instant);
    }

    public record ActiveScope(UUID candidateId, long publicationEpoch, long attempt, String modelGeneration,
            int vectorDimensions, String indexScope) { }

    /** An attempt claimed under one recovery epoch; every write-back of that execution carries it. */
    public record Claim(IndexAttempt attempt, UUID recoveryEpoch) { }

    public record Cleanup(String scope, PublicationPort.Kind kind, UUID subjectId, UUID candidateId,
            long publicationEpoch, long cleanupAttempt, UUID recoveryEpoch) { }

    private record ScopeIdentity(PublicationPort.Kind kind, UUID subjectId, UUID candidateId,
            long publicationEpoch) {
        private boolean matches(PublicationPort.Candidate candidate) {
            return kind == candidate.kind() && subjectId.equals(candidate.subjectId())
                    && candidateId.equals(candidate.candidateId())
                    && publicationEpoch == candidate.publicationEpoch();
        }
    }
}
