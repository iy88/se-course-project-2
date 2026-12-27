package io.github.iy88.project2.model;

import static io.github.iy88.project2.model.ModelAttemptPersistenceIT.BASE;
import static io.github.iy88.project2.model.ModelAttemptPersistenceIT.LEASE;
import static io.github.iy88.project2.model.ModelAttemptPersistenceIT.attemptRow;
import static io.github.iy88.project2.model.ModelAttemptPersistenceIT.count;
import static io.github.iy88.project2.model.ModelAttemptPersistenceIT.studentStage;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.account.quota.AccountQuotaService;
import io.github.iy88.project2.account.quota.QuotaPolicySettings;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import io.github.iy88.project2.model.ModelAttemptFixtures.MutableClock;
import io.github.iy88.project2.search.embedding.JpaModelCallRepository;
import io.github.iy88.project2.search.embedding.ModelCall;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Exercises the real attempt store and budget transactions against a blocked dispatch. */
record DispatchDeadlineChecks(PGSimpleDataSource source, AnnotationConfigApplicationContext context,
        JdbcTemplate jdbc, MutableClock clock) {
    void rejectedBeforeDispatchClosesAttemptAndReleasesBothWindows() {
        var budget = new AccountQuotaService(jdbc, context.getBean(PlatformTransactionManager.class),
                request -> ModelCosting.GENERATION, "pricing-v1", clock);
        budget.bootstrapPolicy(new QuotaPolicySettings(BigDecimal.TEN, BigDecimal.ONE, "pricing-v1"));
        var calls = new QaModelCallService(context.getBean(ModelAttemptStore.class), budget,
                context.getBean(RecordingLimiter.class), "qa-test", clock,
                Duration.ofSeconds(60), Duration.ofSeconds(60), Duration.ofMinutes(3));
        for (boolean expired : List.of(false, true)) {
            clock.reset(BASE);
            var stage = studentStage();
            UUID id = UUID.randomUUID();
            var request = stage.request(id, ModelCosting.GENERATION, BASE);
            var result = calls.callStreamingTask(request, invocation -> {
                if (expired) {
                    clock.reset(BASE.plusSeconds(46));
                    invocation.verifySendWindow();
                }
                throw new IllegalStateException("rejected before provider dispatch");
            });
            assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
            assertThat(attemptRow(id)).containsEntry("sent_at", null).containsEntry("actual_cost", null)
                    .containsEntry("error_code", expired ? "MODEL_SEND_WINDOW_EXPIRED" : "MODEL_PRE_SEND_REJECTED")
                    .containsEntry("ended_at", Timestamp.from(clock.instant()));
            assertThat(count("""
                    SELECT count(*) FROM public.account_llm_budget_reservation WHERE attempt_id = ?
                      AND reservation_status='RELEASED' AND usage_state IS NULL AND reserved_cost=0 AND settled_cost=0
                    """, id)).isOne();
            assertThat(count("""
                    SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?
                      AND reserved_cost=0 AND settled_cost=0
                    """, stage.actorId())).isEqualTo(2);
        }
    }

    void rowWaitAndCommitDelayCannotConsumeAnExpiredGenerationOrRerankPermit() {
        var limiter = context.getBean(RecordingLimiter.class);
        var budget = new AccountQuotaService(jdbc, context.getBean(PlatformTransactionManager.class),
                request -> request.operation() == ModelUsagePort.Operation.GENERATION
                        ? ModelCosting.GENERATION : ModelCosting.INPUT_ONLY, "pricing-v1", clock);
        budget.bootstrapPolicy(new QuotaPolicySettings(BigDecimal.TEN, BigDecimal.ONE, "pricing-v1"));
        var calls = new QaModelCallService(context.getBean(ModelAttemptStore.class), budget, limiter,
                "qa-test", clock, LEASE, LEASE, Duration.ofMinutes(3));
        for (boolean rank : List.of(false, true)) {
            for (boolean waitForRow : List.of(true, false)) {
                clock.reset(BASE);
                limiter.reset();
                limiter.window(BASE.plusSeconds(5), BASE.plusSeconds(60));
                var stage = studentStage();
                var id = UUID.randomUUID();
                var request = rank ? new QaModelCalls.QaCall(null, null, id, null, 1L, null, null, null,
                        null, null, "dashscope", "reranker", ModelUsagePort.Operation.RERANK,
                        ModelUsagePort.Purpose.QA_RERANK, ModelBudgetPort.Actor.account(stage.actorId()),
                        "pricing-v1", ModelCosting.INPUT_ONLY, 100L, BASE.plusSeconds(45), null, 1, null)
                        : stage.request(id, ModelCosting.GENERATION, BASE);
                QaModelCalls.ProviderCallback transport = invocation -> {
                    if (waitForRow) {
                        expireWhileBlocked(id, invocation::verifySendWindow);
                    } else {
                        limiter.afterClaim = () -> clock.reset(BASE.plusSeconds(5));
                        invocation.verifySendWindow();
                    }
                    throw new AssertionError("transport reached with expired permission");
                };
                var result = rank ? calls.call(request, transport) : calls.callStreamingTask(request, transport);
                assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
                assertThat(limiter.verified).hasSize(waitForRow ? 2 : 3);
                assertThat(limiter.released).hasSize(1);
                assertThat(attemptRow(id)).containsEntry("sent_at", null)
                        .containsEntry("error_code", "MODEL_SEND_WINDOW_EXPIRED");
                assertReleased(id, stage.actorId());
            }
        }
    }

    void vectorConfirmationReadsTimeOnlyAfterTheAttemptLock() {
        var repo = new JpaModelCallRepository(context.getBean(EntityManager.class));
        var tx = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
        UUID id = UUID.randomUUID();
        var call = new ModelCall(id, "vendor", "model", ModelUsagePort.Operation.EMBEDDING,
                ModelUsagePort.Purpose.SEARCH_QUERY, BASE, ModelUsagePort.Outcome.PREPARED, null, 1,
                null, null, null, null, null, null, null, null, null, null, null, null);
        var budget = new AccountQuotaService(jdbc, context.getBean(PlatformTransactionManager.class),
                request -> ModelCosting.INPUT_ONLY, "pricing-v1", clock);
        budget.bootstrapPolicy(new QuotaPolicySettings(BigDecimal.TEN, BigDecimal.ONE, "pricing-v1"));
        var student = studentStage().actorId();
        var request = new ModelBudgetPort.AuthorizationRequest(id, ModelBudgetPort.Actor.account(student),
                call.provider(), call.model(), call.operation(), call.purpose(), "pricing-v1", 100L,
                ModelCosting.INPUT_ONLY.estimate(100L), BASE.plusSeconds(45), "permit-" + id, BASE.plusSeconds(60), BASE.plusSeconds(5));
        tx.executeWithoutResult(s -> repo.prepareAuthorized(call, request, budget));
        assertThatThrownBy(() -> expireWhileBlocked(id, () ->
                tx.executeWithoutResult(s -> repo.confirmSent(id, clock))))
                .isInstanceOf(ExecutionException.class).hasRootCauseMessage("Model call dispatch was not confirmed");
        assertThat(attemptRow(id)).containsEntry("sent_at", null);
        var proof = new ModelBudgetPort.ReleaseBasis(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE,
                "SEND_WINDOW_EXPIRED", "PRE_SEND_CANCELLED");
        tx.executeWithoutResult(s -> repo.notSentWithRelease(id, clock.instant(), 5000L,
                "EMBEDDING_SEND_WINDOW_EXPIRED", budget, proof));
        assertReleased(id, student);
    }

    private static void assertReleased(UUID id, UUID student) {
        assertThat(count("""
                SELECT count(*) FROM public.account_llm_budget_reservation WHERE attempt_id = ?
                  AND reservation_status='RELEASED' AND reserved_cost=0 AND settled_cost=0
                """, id)).isOne();
        assertThat(count("""
                SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?
                  AND reserved_cost=0 AND settled_cost=0
                """, student)).isEqualTo(2);
    }

    private void expireWhileBlocked(UUID id, Runnable confirm) throws Exception {
        try (var connection = source.getConnection();
                var lock = connection.prepareStatement("SELECT call_id FROM public.model_attempt WHERE call_id=? FOR UPDATE");
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            connection.setAutoCommit(false);
            int pid = connection.unwrap(org.postgresql.PGConnection.class).getBackendPID();
            lock.setObject(1, id);
            try (var row = lock.executeQuery()) {
                assertThat(row.next()).isTrue();
            }
            var result = pool.submit(confirm);
            try {
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
                while (!Boolean.TRUE.equals(jdbc.queryForObject("""
                        SELECT EXISTS (SELECT FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid)))
                        """, Boolean.class, pid))) {
                    assertThat(System.nanoTime()).as("attempt row lock was not observed").isLessThan(deadline);
                    Thread.sleep(10);
                }
                clock.reset(BASE.plusSeconds(5));
            } finally {
                connection.rollback();
            }
            result.get(5, TimeUnit.SECONDS);
        }
    }
}
