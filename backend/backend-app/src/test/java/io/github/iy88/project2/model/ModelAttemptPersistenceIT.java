package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.github.iy88.project2.account.quota.AccountQuotaService;
import io.github.iy88.project2.account.quota.QuotaPolicySettings;
import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

class ModelAttemptPersistenceIT {
    private static final Duration LEASE = Duration.ofSeconds(30);
    private static final Instant BASE = Instant.parse("2026-12-11T01:00:00Z");
    private static final ModelCosting.Rates SNAPSHOT_RATES = new ModelCosting.Rates(
            new BigDecimal("2"), new BigDecimal("3"), new BigDecimal("1"));

    private static PGSimpleDataSource source;
    private static AnnotationConfigApplicationContext context;
    private static JdbcTemplate jdbc;
    private static MutableClock clock;

    @BeforeAll
    static void start() {
        String url = System.getenv("I02_PG_TEST_URL");
        String username = System.getenv("I02_PG_TEST_USERNAME");
        assumeTrue(url != null && url.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/.+") && username != null,
                "Set I02_PG_TEST_URL and I02_PG_TEST_USERNAME to an isolated loopback PostgreSQL database");
        source = new PGSimpleDataSource();
        source.setURL(url);
        source.setUser(username);
        source.setPassword(System.getenv().getOrDefault("I02_PG_TEST_PASSWORD", ""));
        Flyway.configure().dataSource(source).load().migrate();
        jdbc = new JdbcTemplate(source);
        clock = new MutableClock(BASE);
        context = new AnnotationConfigApplicationContext(TestConfiguration.class);
    }

    @AfterAll
    static void stop() {
        if (context != null) {
            context.close();
        }
    }

    @BeforeEach
    void resetFakes() {
        clock.reset(BASE);
        context.getBean(RecordingBudget.class).reset();
        context.getBean(RecordingLimiter.class).reset();
        context.getBean(RecordingProvider.class).reset();
    }

    @Test
    void exemptUsageCountsOnlyPersonalSentCallsInHalfOpenIntervals() {
        UUID admin = UUID.randomUUID();
        var reader = new AdminUsageReader(jdbc, clock);
        var empty = reader.read(admin);
        assertThat(empty.sevenDay().callCount()).isZero();
        assertThat(empty.sevenDay().knownCost()).isZero();
        assertThat(empty.sevenDay().missingCostCount()).isZero();

        new AdminUsageFixtures(jdbc, BASE).insertBoundaryCalls(admin);
        var usage = reader.read(admin);
        assertThat(usage.observedAt()).isEqualTo(BASE);
        assertThat(usage.fiveHour().knownCost()).isEqualByComparingTo("0.000000000001");
        assertThat(usage.fiveHour().callCount()).isEqualTo(3);
        assertThat(usage.fiveHour().missingCostCount()).isOne();
        assertThat(usage.sevenDay().knownCost()).isEqualByComparingTo("3.700000000001");
        assertThat(usage.sevenDay().callCount()).isEqualTo(5);
        assertThat(usage.sevenDay().missingCostCount()).isOne();
        assertThat(count("SELECT count(*) FROM public.account_llm_quota_window WHERE account_id = ?", admin)).isZero();
    }

    @Test
    void taskModelCallsPersistsSinglePermitSettlementAndCompletionReceipt() {
        var calls = context.getBean(TaskModelCalls.class);
        var attempts = context.getBean(ModelAttemptStore.class);
        var budget = context.getBean(RecordingBudget.class);
        var limiter = context.getBean(RecordingLimiter.class);
        var provider = context.getBean(RecordingProvider.class);
        UUID answerVersionId = UUID.randomUUID();
        UUID generationId = UUID.randomUUID();
        String requestKey = randomRef("request-key");
        String providerRequestId = randomRef("provider-request");
        ModelCompletionReceipt[] receipt = new ModelCompletionReceipt[1];
        provider.respond(invocation -> {
            invocation.verifySendWindow();
            receipt[0] = new ModelCompletionReceipt(generationId, invocation.taskId(), invocation.callId(), 1L, 7L);
            return new QaModelCalls.ProviderReply(true,
                    new ModelBudgetPort.Usage(1000L, 500L, 1500L, null, null, null, 100L),
                    providerRequestId, null, false, false, receipt[0]);
        });
        var request = qaCall(requestKey, answerVersionId, new ModelCosting.Rates(
                new BigDecimal("10"), new BigDecimal("20"), new BigDecimal("30")), BASE.plusSeconds(120));

        QaModelCalls.CallResult result = calls.call(request, provider);

        UUID callId = UUID.nameUUIDFromBytes(requestKey.getBytes(StandardCharsets.UTF_8));
        UUID taskId = provider.invocations.getFirst().taskId();
        UUID itemId = provider.invocations.getFirst().itemId();
        assertThat(result.callId()).isEqualTo(callId);
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(result.outcome()).isEqualTo(ModelUsagePort.Outcome.SUCCEEDED);
        assertThat(result.sent()).isTrue();
        assertThat(result.providerInvoked()).isTrue();
        assertThat(result.costPoints()).isEqualByComparingTo("0.003400000000");
        assertThat(result.errorCode()).isNull();
        assertThat(result.providerRequestId()).isEqualTo(providerRequestId);

        assertThat(provider.invocations).hasSize(1);
        var invocation = provider.invocations.getFirst();
        assertThat(invocation.callId()).isEqualTo(callId);
        assertThat(invocation.answerVersionId()).isEqualTo(answerVersionId);
        assertThat(invocation.sentAt()).isEqualTo(BASE);
        assertThat(invocation.sendBefore()).isEqualTo(BASE.plus(LEASE));
        assertThat(limiter.requests).hasSize(1);
        assertThat(limiter.requests.getFirst().callId()).isEqualTo(callId);
        assertThat(limiter.requests.getFirst().quotaGroup()).isEqualTo("qa-test");
        // Check once at admission and once directly before provider send.
        assertThat(limiter.verified).containsExactly(callId.toString(), callId.toString());
        assertThat(limiter.released).containsExactly(callId.toString());
        assertThat(budget.authorizationRequests).hasSize(1);
        var authorizationRequest = budget.authorizationRequests.getFirst();
        assertThat(authorizationRequest.attemptId()).isEqualTo(callId);
        assertThat(authorizationRequest.actor().accountId()).isEqualTo(request.actor().accountId());
        assertThat(budget.settlements).hasSize(1);
        var settlement = budget.settlements.getFirst();
        assertThat(settlement.attemptId()).isEqualTo(callId);
        assertThat(settlement.costPoints()).isEqualByComparingTo("0.003400000000");
        assertThat(settlement.state()).isEqualTo(ModelBudgetPort.SettlementState.ACTUAL);
        assertThat(settlement.providerRequestId()).isEqualTo(providerRequestId);
        assertThat(settlement.outcome()).isEqualTo(ModelUsagePort.Outcome.SUCCEEDED);
        assertThat(budget.releases).isEmpty();

        verifyAttempt(callId, taskId, itemId, answerVersionId, providerRequestId, request);
        var taskRow = jdbc.queryForMap("SELECT state, dispatch_no, execution_epoch, ended_at, result_ref "
                + "FROM public.model_task WHERE id = ?", taskId);
        assertThat(taskRow.get("state")).isEqualTo("SUCCEEDED");
        assertThat(taskRow.get("dispatch_no")).isEqualTo(1L);
        assertThat(taskRow.get("execution_epoch")).isEqualTo(1L);
        assertThat(instant(taskRow, "ended_at")).isEqualTo(BASE);
        assertThat(taskRow.get("result_ref")).isEqualTo(callId.toString());
        var itemRow = jdbc.queryForMap(
                "SELECT state, attempt_count, result_ref FROM public.model_task_item WHERE id = ?", itemId);
        assertThat(itemRow.get("state")).isEqualTo("SUCCEEDED");
        assertThat(itemRow.get("attempt_count")).isEqualTo(1);
        assertThat(itemRow.get("result_ref")).isEqualTo(callId.toString());
        assertThat(attempts.findCompletionReceipt(taskId)).contains(receipt[0]);
        assertThat(attempts.findLatestCompletionReceipt(generationId)).contains(receipt[0]);
        assertThat(count("SELECT count(*) FROM public.model_completion_receipt WHERE task_id = ?", taskId)).isOne();

        assertThatThrownBy(() -> calls.call(request, provider))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Stage already claimed");
        assertThat(provider.invocations).hasSize(1);
        assertThat(limiter.requests).hasSize(1);
        assertThat(budget.authorizationRequests).hasSize(1);
        assertThat(budget.settlements).hasSize(1);
        assertThat(count("SELECT count(*) FROM public.model_task WHERE caller = ?", request.caller())).isOne();
        assertThat(count("SELECT count(*) FROM public.model_attempt WHERE task_id = ?", taskId)).isOne();
        assertThat(count("SELECT count(*) FROM public.model_completion_receipt WHERE task_id = ?", taskId)).isOne();
    }

    private void verifyAttempt(UUID callId, UUID taskId, UUID itemId, UUID answerVersionId,
            String providerRequestId, QaModelCalls.QaCall request) {
        Map<String, Object> attempt = attemptRow(callId);
        assertThat(attempt.get("task_id")).isEqualTo(taskId);
        assertThat(attempt.get("item_id")).isEqualTo(itemId);
        assertThat(attempt.get("answer_version_id")).isEqualTo(answerVersionId);
        assertThat(attempt.get("execution_epoch")).isEqualTo(1L);
        assertThat(attempt.get("operation")).isEqualTo("GENERATION");
        assertThat(attempt.get("purpose")).isEqualTo("QA_GENERATION");
        assertThat(attempt.get("outcome")).isEqualTo("SUCCEEDED");
        assertThat(attempt.get("outbound_state")).isEqualTo("SENT");
        assertThat(instant(attempt, "started_at")).isEqualTo(BASE);
        assertThat(instant(attempt, "sent_at")).isEqualTo(BASE);
        assertThat(instant(attempt, "ended_at")).isEqualTo(BASE);
        assertThat(attempt.get("latency_ms")).isEqualTo(0L);
        assertThat(attempt.get("tokens_in")).isEqualTo(1000L);
        assertThat(attempt.get("tokens_out")).isEqualTo(500L);
        assertThat(attempt.get("total_tokens")).isEqualTo(1500L);
        assertThat(attempt.get("cache_hit_input_tokens")).isEqualTo(100L);
        assertThat(attempt.get("provider_request_id")).isEqualTo(providerRequestId);
        assertThat(attempt.get("error_code")).isNull();
        assertThat(attempt.get("account_id")).isEqualTo(request.actor().accountId());
        assertThat(attempt.get("budget_mode")).isEqualTo("STUDENT_OR_TEACHER");
        assertThat(attempt.get("pricing_version")).isEqualTo("pricing-v1");
        assertThat((BigDecimal) attempt.get("estimated_cost")).isEqualByComparingTo("0.010000000000");
        assertThat((BigDecimal) attempt.get("actual_cost")).isEqualByComparingTo("0.003400000000");
        assertThat((BigDecimal) attempt.get("input_credit_rate")).isEqualByComparingTo("2.000000");
        assertThat((BigDecimal) attempt.get("output_credit_rate")).isEqualByComparingTo("3.000000");
        assertThat((BigDecimal) attempt.get("cache_hit_credit_rate")).isEqualByComparingTo("1.000000");
        assertThat(attempt.get("provider_permit_ref")).isEqualTo(callId.toString());
        assertThat(instant(attempt, "authorized_at")).isEqualTo(BASE);
        assertThat(instant(attempt, "send_before")).isEqualTo(BASE.plus(LEASE));
        assertThat(instant(attempt, "provider_permit_expires_at")).isEqualTo(BASE.plus(LEASE).plusSeconds(1));
        assertThat(attempt.get("budget_reservation_id")).isNotNull();
    }

    @Test
    void successfulProviderResponseWithoutUsagePreservesNullsAndRealCompletion() {
        var calls = context.getBean(TaskModelCalls.class);
        var stage = RunningQaStage.insert(jdbc, BASE);
        UUID id = UUID.randomUUID();
        var receipt = new ModelCompletionReceipt(stage.generationId(), stage.taskId(), stage.streamAttemptId(),
                stage.executionEpoch(), 0L);
        var result = calls.callStreamingTask(stage.request(id, SNAPSHOT_RATES, BASE), invocation -> {
            invocation.verifySendWindow();
            return new QaModelCalls.ProviderReply(true, ModelBudgetPort.Usage.EMPTY, "provider-no-usage",
                    null, false, false, receipt);
        });
        assertThat(result.succeeded()).isTrue();
        assertThat(count("""
                SELECT count(*) FROM public.model_attempt a
                JOIN public.model_completion_receipt r ON r.task_id = a.task_id
                WHERE a.call_id = ? AND a.outcome = 'SUCCEEDED' AND a.tokens_in IS NULL
                  AND a.tokens_out IS NULL AND a.total_tokens IS NULL AND a.cache_hit_input_tokens IS NULL
                """, id)).isOne();
        var usage = new JpaAnswerUsageReader(context.getBean(EntityManager.class)).read(stage.answerId());
        assertThat(usage).isEqualTo(AnswerUsage.unknown());
        verifyUnsealedOutput(stage, id);
    }

    private static void verifyUnsealedOutput(RunningQaStage stage, UUID id) {
        var named = new org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate(jdbc);
        var params = Map.of("generationId", stage.generationId(), "taskId", stage.taskId(),
                "answerId", stage.answerId(), "sealed", false);
        String check = io.github.iy88.project2.qa.generation.QaGenerationRepository.RECORDED_OUTPUT;
        assertThat(named.queryForObject(check, params, Boolean.class)).isFalse();
        jdbc.update("""
                INSERT INTO public.qa_llm_message
                    (message_id, role, message_status, content, source, answer_version_id)
                VALUES (?, 'ASSISTANT', 'STREAMING', '回答正文', 'ASSISTANT_OUTPUT', ?)
                """, stage.answerId(), stage.answerId());
        jdbc.update("""
                INSERT INTO public.qa_llm_call
                    (call_id, generation_id, stage, call_status, output_status, output_message_id, output_bound_at)
                VALUES (?, ?, 'GENERATE', 'SUCCEEDED', 'PARTIAL', ?, clock_timestamp())
                """, id, stage.generationId(), stage.answerId());
        assertThat(named.queryForObject(check, params, Boolean.class)).isFalse();
        UUID input = UUID.randomUUID();
        jdbc.update("""
                INSERT INTO public.qa_llm_message (message_id, role, message_status, content, source, sealed_at)
                VALUES (?, 'USER', 'COMPLETED', '输入', 'EFFECTIVE_INPUT', clock_timestamp())
                """, input);
        jdbc.update("INSERT INTO public.qa_llm_call_input (call_id, ordinal, message_id) VALUES (?, 0, ?)",
                id, input);
        assertThat(named.queryForObject(check, params, Boolean.class)).isTrue();
    }

    @Test
    void lostItemWriteRollsBackAttemptAndCompletionEvenAfterProviderSuccess() {
        var calls = context.getBean(TaskModelCalls.class);
        var stage = RunningQaStage.insert(jdbc, BASE);
        UUID id = UUID.randomUUID();
        var receipt = new ModelCompletionReceipt(stage.generationId(), stage.taskId(), stage.streamAttemptId(),
                stage.executionEpoch(), 0L);
        var request = stage.request(id, SNAPSHOT_RATES, BASE);
        assertThatThrownBy(() -> calls.callStreamingTask(request, invocation -> {
            invocation.verifySendWindow();
            jdbc.update("UPDATE public.model_task_item SET state = 'FAILED' WHERE id = ?", stage.itemId());
            return new QaModelCalls.ProviderReply(true, ModelBudgetPort.Usage.EMPTY, "provider-success",
                    null, false, false, receipt);
        })).isInstanceOf(IllegalStateException.class).hasMessage("MODEL_TASK_RECORD_FAILED");
        assertThat(count("SELECT count(*) FROM public.model_completion_receipt WHERE task_id = ?",
                stage.taskId())).isZero();
        assertThat(count("SELECT count(*) FROM public.model_attempt WHERE call_id = ? AND outcome = 'SUCCEEDED'",
                id)).isZero();
    }

    @Test
    void stagedStreamingCallRegistersTaskAndPersistsItsCompletionAgainstTheQaStream() {
        var outbound = context.getBean(TaskModelCalls.class);
        var attempts = context.getBean(ModelAttemptStore.class);
        var provider = context.getBean(RecordingProvider.class);
        var budget = context.getBean(RecordingBudget.class);
        var stage = RunningQaStage.insert(jdbc, BASE);
        UUID callId = UUID.randomUUID();
        long finalBatchNo = 7L;
        var receipt = new ModelCompletionReceipt(stage.generationId(), stage.taskId(), stage.streamAttemptId(),
                stage.executionEpoch(), finalBatchNo);
        var request = stage.request(callId, SNAPSHOT_RATES, BASE);
        assertThat(count("SELECT count(*) FROM public.model_task WHERE id = ?", stage.taskId())).isZero();
        provider.respond(invocation -> {
            invocation.verifySendWindow();
            assertThat(invocation.taskId()).isEqualTo(stage.taskId());
            assertThat(invocation.itemId()).isEqualTo(stage.itemId());
            assertThat(invocation.callId()).isEqualTo(callId);
            assertThat(count("""
                    SELECT count(*) FROM public.model_task t JOIN public.model_task_item i ON i.task_id = t.id
                    WHERE t.id = ? AND i.id = ? AND t.state = 'RUNNING' AND i.state = 'RUNNING'
                      AND t.execution_epoch = ?
                    """, stage.taskId(), stage.itemId(), stage.executionEpoch())).isOne();
            jdbc.update("UPDATE public.qa_generation SET committed_batch_no = ? WHERE id = ?",
                    finalBatchNo, stage.generationId());
            return new QaModelCalls.ProviderReply(true,
                    new ModelBudgetPort.Usage(1000L, 500L, 1500L, null, null, null, 100L),
                    "fixture-provider-response", null, false, false, receipt);
        });

        var result = outbound.callStreamingTask(request, provider);

        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.SUCCEEDED);
        assertThat(result.callId()).isEqualTo(callId);
        assertThat(budget.settlements).singleElement()
                .satisfies(settlement -> assertThat(settlement.attemptId()).isEqualTo(callId));
        assertThat(attempts.findLatestCompletionReceipt(stage.generationId())).contains(receipt);
        assertThat(count("""
                SELECT count(*) FROM public.qa_generation_model_stage s
                JOIN public.model_task t ON t.id = s.task_id
                JOIN public.model_task_item i ON i.id = s.item_id AND i.task_id = t.id
                JOIN public.model_attempt a ON a.task_id = t.id AND a.item_id = i.id
                JOIN public.model_completion_receipt r ON r.task_id = t.id AND r.generation_id = s.generation_id
                JOIN public.qa_generation g ON g.id = s.generation_id AND g.stream_attempt_id = r.attempt_id
                WHERE s.task_id = ? AND t.execution_epoch = s.execution_epoch
                  AND t.request_id = s.task_id AND t.business_ref = CAST(s.generation_id AS text)
                  AND t.state = 'SUCCEEDED' AND i.state = 'SUCCEEDED' AND a.outcome = 'SUCCEEDED'
                  AND i.attempt_count = 1 AND i.result_ref = t.result_ref AND t.result_ref = CAST(a.call_id AS text)
                  AND a.call_id = ? AND a.execution_epoch = s.execution_epoch
                  AND a.answer_version_id = g.answer_version_id
                  AND g.stream_producer_execution_epoch = r.producer_execution_epoch
                  AND g.committed_batch_no = r.final_batch_no
                """, stage.taskId(), callId)).isOne();

        var replay = outbound.callStreamingTask(request, provider);
        assertThat(replay.state()).isEqualTo(QaModelCalls.CallState.ALREADY_PREPARED);
        assertThat(provider.invocations).hasSize(1);
        assertThat(budget.settlements).hasSize(1);
        assertThat(count("SELECT count(*) FROM public.model_attempt WHERE task_id = ?", stage.taskId())).isOne();
        assertThat(attempts.findCompletionReceipt(stage.taskId())).contains(receipt);
    }

    @Test
    void streamingTimeoutFinalizesAttemptAndBothBudgetWindows() {
        var budget = new AccountQuotaService(jdbc, context.getBean(PlatformTransactionManager.class), clock);
        budget.bootstrapPolicy(new QuotaPolicySettings(BigDecimal.TEN, BigDecimal.ONE, "pricing-v1"));
        var calls = new QaModelCallService(context.getBean(ModelAttemptStore.class), budget,
                context.getBean(RecordingLimiter.class), "qa-test", clock);
        var partial = new ModelBudgetPort.Usage(99L, 1L, 100L, null, null, null);
        verifyTimeout(calls, budget, ModelBudgetPort.Usage.EMPTY, null, "RELEASED", "UNKNOWN", "0");
        verifyTimeout(calls, budget, partial, null, "SETTLED", "ACTUAL", "0.000100");
        verifyTimeout(calls, budget, ModelBudgetPort.Usage.EMPTY, partial, "SETTLED", "PARTIAL", "0.000100");
        var inputOnly = new ModelBudgetPort.Usage(99L, null, null, null, null, null, 4L);
        verifyTimeout(calls, budget, ModelBudgetPort.Usage.EMPTY, inputOnly, "SETTLED", "PARTIAL", "0.000099");
        verifyTimeout(calls, budget, partial, inputOnly, "SETTLED", "ACTUAL", "0.000100");
        verifyRecovery(calls, budget, inputOnly);
    }

    @Test
    void rejectedBeforeDispatchClosesAttemptAndReleasesBothWindows() {
        var budget = new AccountQuotaService(jdbc, context.getBean(PlatformTransactionManager.class), clock);
        budget.bootstrapPolicy(new QuotaPolicySettings(BigDecimal.TEN, BigDecimal.ONE, "pricing-v1"));
        var calls = new QaModelCallService(context.getBean(ModelAttemptStore.class), budget,
                context.getBean(RecordingLimiter.class), "qa-test", clock);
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

    private static void verifyTimeout(QaModelCallService calls, AccountQuotaService budget,
            ModelBudgetPort.Usage reported, ModelBudgetPort.Usage progress, String status, String usageState,
            String expectedCost) {
        var stage = studentStage();
        UUID id = UUID.randomUUID();
        var request = stage.request(id, ModelCosting.GENERATION, BASE);
        String code = reported.hasReportedUsage() || progress != null
                ? "GENERATION_IDLE_TIMEOUT" : "GENERATION_FIRST_RESPONSE_TIMEOUT";
        var result = calls.callStreamingTask(request, invocation -> {
            invocation.verifySendWindow();
            if (progress != null) {
                budget.updateInFlightUsage(id, 1, progress);
            }
            return new QaModelCalls.ProviderReply(false, reported, null, code, true, false, null);
        });
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.UNKNOWN);
        var effective = "PARTIAL".equals(usageState) ? progress : reported;
        assertThat(result.usage()).isEqualTo(effective);
        assertThat(result.costPoints()).isEqualTo(ModelCosting.GENERATION.cost(effective));
        assertThat(calls.callStreamingTask(request, invocation -> {
            throw new AssertionError("Already finished attempt dispatched again");
        }).state()).isEqualTo(QaModelCalls.CallState.ALREADY_PREPARED);
        verifyUsage(stage, id, code, effective, status, usageState, expectedCost);
    }

    private static void verifyRecovery(QaModelCallService calls, AccountQuotaService budget,
            ModelBudgetPort.Usage progress) {
        var stage = studentStage();
        UUID id = UUID.randomUUID();
        var request = stage.request(id, ModelCosting.GENERATION, BASE);
        assertThatThrownBy(() -> calls.callStreamingTask(request, invocation -> {
            invocation.verifySendWindow();
            budget.updateInFlightUsage(id, 1, progress);
            throw new AssertionError("worker terminated");
        })).isInstanceOf(AssertionError.class).hasMessage("worker terminated");
        var attempts = context.getBean(ModelAttemptStore.class);
        attempts.recoverExpired(BASE.plusSeconds(600), Duration.ZERO, budget);
        attempts.recoverExpired(BASE.plusSeconds(600), Duration.ZERO, budget);
        verifyUsage(stage, id, "MODEL_RECOVERY_UNKNOWN", progress, "SETTLED", "PARTIAL", "0.000099");
    }

    private static RunningQaStage studentStage() {
        var stage = RunningQaStage.insert(jdbc, BASE);
        jdbc.update("""
                INSERT INTO public.account (id, email_normalized, display_name, password_hash, email_verified_at,
                    role, teacher_qualification_status, account_status, credential_version, revision, created_at, updated_at)
                VALUES (?, ?, 'Quota Test', 'synthetic-hash', now(), 'STUDENT', 'NONE', 'ENABLED', 1, 1, now(), now())
                """, stage.actorId(), stage.actorId() + "@example.test");
        return stage;
    }

    private static void verifyUsage(RunningQaStage stage, UUID id, String code, ModelBudgetPort.Usage effective,
            String status, String usageState, String expectedCost) {
        assertThat(attemptRow(id)).containsEntry("outcome", "UNKNOWN").containsEntry("error_code", code)
                .containsEntry("tokens_in", effective.tokensIn()).containsEntry("tokens_out", effective.tokensOut())
                .containsEntry("cache_hit_input_tokens", effective.cacheHitTokens())
                .containsEntry("total_tokens", effective.totalTokens())
                .containsEntry("actual_cost", ModelCosting.GENERATION.cost(effective));
        var answer = new JpaAnswerUsageReader(context.getBean(EntityManager.class)).read(stage.answerId());
        assertThat(answer.inputTokens()).isEqualTo(effective.tokensIn());
        assertThat(answer.outputTokens()).isEqualTo(effective.tokensOut());
        assertThat(answer.cacheHitInputTokens()).isEqualTo(effective.cacheHitTokens());
        assertThat(jdbc.queryForMap("""
                SELECT reservation_status, usage_state FROM public.account_llm_budget_reservation WHERE attempt_id = ?
                """, id)).containsEntry("reservation_status", status).containsEntry("usage_state", usageState);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM public.account_llm_quota_window
                WHERE account_id = ? AND reserved_cost = 0 AND settled_cost = ?
                """, Integer.class, stage.actorId(), new BigDecimal(expectedCost))).isEqualTo(2);
    }

    @Test
    void heartbeatsFenceRecoveryUntilWorkerDisappearsWithoutReopeningDispatch() {
        var tasks = context.getBean(ModelTaskService.class);
        var attempts = context.getBean(ModelAttemptStore.class);
        var budget = context.getBean(RecordingBudget.class);
        var task = submitAndClaim(tasks, "heartbeat");
        var call = UUID.randomUUID();
        var expires = BASE.plusSeconds(60);
        attempts.prepareAuthorized(preparedCall(call, task.id(), task.items().getFirst().id(),
                task.executionEpoch(), BASE, call, expires, SNAPSHOT_RATES, randomRef("heartbeat")),
                authorizationRequest(call, UUID.randomUUID(), "test", BASE.plusSeconds(1), expires,
                        BASE.plusSeconds(120)), budget);
        assertThat(attempts.renew(call, BASE, expires)).isFalse();
        assertThat(attempts.confirmDispatch(call, BASE)).isTrue();
        for (int seconds = 15; seconds <= 300; seconds += 15) {
            Instant now = BASE.plusSeconds(seconds);
            assertThat(attempts.renew(call, now, now.plusSeconds(60))).isTrue();
            attempts.recoverExpired(now, Duration.ofSeconds(90), budget);
            assertThat(attemptRow(call).get("outcome")).isEqualTo("PREPARED");
        }
        assertThat(jdbc.queryForObject("""
                SELECT execution_deadline >= ? AND deadline >= ?
                FROM public.model_task WHERE id = ?
                """, Boolean.class, java.sql.Timestamp.from(BASE.plusSeconds(360)),
                java.sql.Timestamp.from(BASE.plusSeconds(360)), task.id())).isTrue();
        assertThat(attempts.confirmDispatch(call, BASE.plusSeconds(300))).isFalse();
        Instant stale = BASE.plusSeconds(361);
        assertThat(attempts.renew(call, stale, stale.plusSeconds(60))).isFalse();
        attempts.recoverExpired(stale, Duration.ofSeconds(90), budget);
        attempts.recoverExpired(stale, Duration.ofSeconds(90), budget);
        assertThat(attemptRow(call).get("outcome")).isEqualTo("UNKNOWN");
        assertThat(budget.releases).filteredOn(release -> release.attemptId().equals(call)).hasSize(1);
        assertThat(budget.authorizationRequests).hasSize(1);
    }

    @Test
    void attemptStoreEnforcesOneTimeDispatchAndRollsBackConflictingReceipt() {
        var tasks = context.getBean(ModelTaskService.class);
        var attempts = context.getBean(ModelAttemptStore.class);
        var budget = context.getBean(RecordingBudget.class);
        var task = submitAndClaim(tasks, "direct");
        UUID itemId = task.items().getFirst().id();
        UUID callId = UUID.randomUUID();
        UUID generationId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        var callRates = new ModelCosting.Rates(new BigDecimal("9"), new BigDecimal("9"), new BigDecimal("9"));
        var prepared = preparedCall(callId, task.id(), itemId, task.executionEpoch(), BASE, callId,
                BASE.plusSeconds(90), callRates, randomRef("key"));
        var request = authorizationRequest(callId, accountId, "pricing-direct",
                BASE.plusSeconds(60), BASE.plusSeconds(90), BASE.plusSeconds(120));

        var authorization = attempts.prepareAuthorized(prepared, request, budget);
        assertThat(authorization.accountId()).isEqualTo(request.actor().accountId());
        assertThat(authorization.tokenCreditRates()).isEqualTo(SNAPSHOT_RATES);
        assertThat(budget.authorizationRequests).hasSize(1);
        assertThatThrownBy(() -> attempts.prepareAuthorized(prepared, request, budget))
                .isInstanceOf(ModelCallRejectedException.class)
                .hasMessage("DUPLICATE_CALL");
        assertThat(budget.authorizationRequests).hasSize(1);
        assertThat(attempts.confirmDispatch(callId, BASE)).isTrue();
        assertThat(attempts.confirmDispatch(callId, BASE.plusSeconds(1))).isFalse();
        assertThat(attemptRow(callId).get("outbound_state")).isEqualTo("SENT");

        var usage = new ModelBudgetPort.Usage(1000L, 500L, 1500L, null, null, null, 100L);
        var cost = new BigDecimal("0.003400000000");
        var settlement = new ModelBudgetPort.Settlement(callId, cost, usage,
                ModelBudgetPort.SettlementState.ACTUAL, "req-direct", ModelUsagePort.Outcome.SUCCEEDED);
        var receipt = new ModelCompletionReceipt(generationId, task.id(), callId, task.executionEpoch(), 4L);
        assertThat(attempts.finishSettled(settlement, BASE.plusSeconds(5), 5000L, null, budget, false, receipt))
                .contains(settlement);
        assertThat(budget.settlements).hasSize(1);
        assertThat(attempts.findCompletionReceipt(task.id())).contains(receipt);
        Map<String, Object> finished = attemptRow(callId);
        assertThat(finished.get("outcome")).isEqualTo("SUCCEEDED");
        assertThat(finished.get("tokens_in")).isEqualTo(1000L);
        assertThat(finished.get("tokens_out")).isEqualTo(500L);
        assertThat(finished.get("total_tokens")).isEqualTo(1500L);
        assertThat(finished.get("cache_hit_input_tokens")).isEqualTo(100L);
        assertThat((BigDecimal) finished.get("actual_cost")).isEqualByComparingTo("0.003400000000");
        assertThat((BigDecimal) finished.get("input_credit_rate")).isEqualByComparingTo("2.000000");
        assertThat(instant(finished, "ended_at")).isEqualTo(BASE.plusSeconds(5));
        assertThat(attempts.finishSettled(settlement, BASE.plusSeconds(6), 6000L, null, budget, false, receipt))
                .isEmpty();
        assertThat(budget.settlements).hasSize(1);
        assertThat(attemptRow(callId).get("ended_at")).isEqualTo(jdbcTimestamp(BASE.plusSeconds(5)));
        assertThat(attempts.recordCompletionReceipt(receipt)).isTrue();
        assertThat(count("SELECT count(*) FROM public.model_completion_receipt WHERE task_id = ?", task.id()))
                .isOne();
        var conflicting = new ModelCompletionReceipt(generationId, task.id(), callId, task.executionEpoch(), 5L);
        assertThatThrownBy(() -> attempts.recordCompletionReceipt(conflicting))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MODEL_COMPLETION_RECEIPT_CONFLICT");
        assertThatThrownBy(() -> jdbc.update(
                "UPDATE public.model_completion_receipt SET final_batch_no = 9 WHERE task_id = ?", task.id()))
                .isInstanceOf(DataAccessException.class);
        assertThatThrownBy(() -> jdbc.update(
                "DELETE FROM public.model_completion_receipt WHERE task_id = ?", task.id()))
                .isInstanceOf(DataAccessException.class);

        verifyRollback(tasks, attempts, accountId, callRates, budget);
    }

    private void verifyRollback(ModelTaskService tasks, ModelAttemptStore attempts, UUID accountId,
            ModelCosting.Rates callRates, RecordingBudget budget) {
        var rollbackTask = submitAndClaim(tasks, "rollback");
        UUID rollbackCallId = UUID.randomUUID();
        var existingReceipt = new ModelCompletionReceipt(UUID.randomUUID(), rollbackTask.id(), rollbackCallId,
                rollbackTask.executionEpoch(), 99L);
        assertThat(attempts.recordCompletionReceipt(existingReceipt)).isTrue();
        var rollbackPrepared = preparedCall(rollbackCallId, rollbackTask.id(), rollbackTask.items().getFirst().id(),
                rollbackTask.executionEpoch(), BASE, rollbackCallId, BASE.plusSeconds(90), callRates,
                randomRef("rollback-key"));
        var rollbackRequest = authorizationRequest(rollbackCallId, accountId,
                "pricing-rollback", BASE.plusSeconds(60), BASE.plusSeconds(90), BASE.plusSeconds(120));
        attempts.prepareAuthorized(rollbackPrepared, rollbackRequest, budget);
        assertThat(attempts.confirmDispatch(rollbackCallId, BASE)).isTrue();
        var rollbackCost = new BigDecimal("0.000340000000");
        var rollbackUsage = new ModelBudgetPort.Usage(100L, 50L, 150L, null, null, null, 10L);
        var rollbackSettlement = new ModelBudgetPort.Settlement(rollbackCallId, rollbackCost, rollbackUsage,
                ModelBudgetPort.SettlementState.ACTUAL, "req-rollback", ModelUsagePort.Outcome.SUCCEEDED);
        var conflictingReceipt = new ModelCompletionReceipt(UUID.randomUUID(), rollbackTask.id(), rollbackCallId,
                rollbackTask.executionEpoch(), 100L);
        assertThatThrownBy(() -> attempts.finishSettled(rollbackSettlement, BASE.plusSeconds(5), 5000L,
                null, budget, false, conflictingReceipt))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("MODEL_COMPLETION_RECEIPT_CONFLICT");
        assertThat(budget.settlements).hasSize(1);
        Map<String, Object> rolledBack = attemptRow(rollbackCallId);
        assertThat(rolledBack.get("outcome")).isEqualTo("PREPARED");
        assertThat(rolledBack.get("ended_at")).isNull();
        assertThat(rolledBack.get("tokens_in")).isNull();
        assertThat(rolledBack.get("outbound_state")).isEqualTo("SENT");
        assertThat(instant(rolledBack, "sent_at")).isEqualTo(BASE);
        Map<String, Object> rollbackTaskRow = jdbc.queryForMap(
                "SELECT state, ended_at, result_ref, execution_epoch FROM public.model_task WHERE id = ?",
                rollbackTask.id());
        assertThat(rollbackTaskRow.get("state")).isEqualTo("RUNNING");
        assertThat(rollbackTaskRow.get("ended_at")).isNull();
        assertThat(rollbackTaskRow.get("result_ref")).isNull();
        Map<String, Object> rollbackItemRow = jdbc.queryForMap(
                "SELECT state, attempt_count, result_ref FROM public.model_task_item WHERE id = ?",
                rollbackTask.items().getFirst().id());
        assertThat(rollbackItemRow.get("state")).isEqualTo("QUEUED");
        assertThat(rollbackItemRow.get("attempt_count")).isEqualTo(0);
        assertThat(rollbackItemRow.get("result_ref")).isNull();
        assertThat(attempts.findCompletionReceipt(rollbackTask.id())).contains(existingReceipt);
    }

    @Test
    void deadlineAndProviderTimeoutFinalizeOnceAndRecoverExpiredUnsentWithoutResend() {
        var calls = context.getBean(TaskModelCalls.class);
        var callService = context.getBean(QaModelCallService.class);
        var tasks = context.getBean(ModelTaskService.class);
        var attempts = context.getBean(ModelAttemptStore.class);
        var budget = context.getBean(RecordingBudget.class);
        var limiter = context.getBean(RecordingLimiter.class);
        var provider = context.getBean(RecordingProvider.class);
        UUID accountId = UUID.randomUUID();
        var callRates = new ModelCosting.Rates(new BigDecimal("2"), new BigDecimal("3"), new BigDecimal("1"));

        var expiredCall = new QaModelCalls.QaCall(null, null, UUID.randomUUID(), null, 0L, null, null,
                null, null, null, "dashscope", "qwen", ModelUsagePort.Operation.GENERATION,
                ModelUsagePort.Purpose.QA_GENERATION, ModelBudgetPort.Actor.account(accountId),
                "pricing-v1", callRates, 100L, BASE, null, null, null);
        var deadlineResult = callService.call(expiredCall, provider);
        assertThat(deadlineResult.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
        assertThat(deadlineResult.errorCode()).isEqualTo("MODEL_DEADLINE_EXPIRED");
        assertThat(deadlineResult.sent()).isFalse();
        assertThat(deadlineResult.providerInvoked()).isFalse();
        assertThat(limiter.requests).isEmpty();
        assertThat(budget.authorizationRequests).isEmpty();
        assertThat(provider.invocations).isEmpty();
        assertThat(count("SELECT count(*) FROM public.model_attempt WHERE call_id = ?", expiredCall.callId()))
                .isZero();

        clock.reset(BASE);
        budget.reset();
        limiter.reset();
        provider.reset();
        limiter.window(BASE.plusSeconds(30), BASE.plusSeconds(60));
        provider.respond(invocation -> {
            invocation.verifySendWindow();
            clock.reset(BASE.plusSeconds(31));
            throw new IllegalStateException("provider timed out after dispatch");
        });
        String timeoutKey = randomRef("timeout-key");
        var timeoutRequest = qaCall(timeoutKey, UUID.randomUUID(), callRates, BASE.plusSeconds(120));
        QaModelCalls.CallResult timeoutResult = calls.call(timeoutRequest, provider);

        UUID timeoutCallId = UUID.nameUUIDFromBytes(timeoutKey.getBytes(StandardCharsets.UTF_8));
        UUID timeoutTaskId = provider.invocations.getFirst().taskId();
        assertThat(timeoutResult.callId()).isEqualTo(timeoutCallId);
        assertThat(timeoutResult.state()).isEqualTo(QaModelCalls.CallState.UNKNOWN);
        assertThat(timeoutResult.outcome()).isEqualTo(ModelUsagePort.Outcome.UNKNOWN);
        assertThat(timeoutResult.sent()).isTrue();
        assertThat(timeoutResult.providerInvoked()).isTrue();
        assertThat(timeoutResult.errorCode()).isEqualTo("MODEL_PROVIDER_RESULT_UNKNOWN");
        assertThat(timeoutResult.costPoints()).isNull();
        assertThat(limiter.released).containsExactly(timeoutCallId.toString());
        assertThat(budget.authorizationRequests).hasSize(1);
        assertThat(budget.releases).isEmpty();
        assertThat(budget.settlements).singleElement().satisfies(settlement -> {
            assertThat(settlement.attemptId()).isEqualTo(timeoutCallId);
            assertThat(settlement.state()).isEqualTo(ModelBudgetPort.SettlementState.UNKNOWN);
            assertThat(settlement.costPoints()).isNull();
        });
        Map<String, Object> timedOut = attemptRow(timeoutCallId);
        assertThat(timedOut.get("outcome")).isEqualTo("UNKNOWN");
        assertThat(timedOut.get("error_code")).isEqualTo("MODEL_PROVIDER_RESULT_UNKNOWN");
        assertThat(timedOut.get("outbound_state")).isEqualTo("SENT");
        assertThat(instant(timedOut, "sent_at")).isEqualTo(BASE);
        assertThat(instant(timedOut, "ended_at")).isEqualTo(BASE.plusSeconds(31));
        assertThat(timedOut.get("latency_ms")).isEqualTo(31_000L);
        assertThat(timedOut.get("tokens_in")).isNull();
        assertThat(timedOut.get("actual_cost")).isNull();
        var timeoutTaskRow = jdbc.queryForMap(
                "SELECT state, ended_at, result_ref FROM public.model_task WHERE id = ?", timeoutTaskId);
        assertThat(timeoutTaskRow.get("state")).isEqualTo("FAILED");
        assertThat(instant(timeoutTaskRow, "ended_at")).isEqualTo(BASE.plusSeconds(31));
        assertThat(timeoutTaskRow.get("result_ref")).isEqualTo(timeoutCallId.toString());
        var timeoutItemRow = jdbc.queryForMap(
                "SELECT state, attempt_count, result_ref FROM public.model_task_item WHERE id = ?",
                provider.invocations.getFirst().itemId());
        assertThat(timeoutItemRow.get("state")).isEqualTo("FAILED");
        assertThat(timeoutItemRow.get("attempt_count")).isEqualTo(1);
        assertThatThrownBy(() -> calls.call(timeoutRequest, provider))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Stage already claimed");
        assertThat(provider.invocations).hasSize(1);
        assertThat(limiter.requests).hasSize(1);
        assertThat(budget.authorizationRequests).hasSize(1);
        assertThat(budget.settlements).hasSize(1);
        assertThat(count("SELECT count(*) FROM public.model_attempt WHERE task_id = ?", timeoutTaskId)).isOne();

        verifyUnsentRecovery(tasks, attempts, accountId, callRates, budget, calls, limiter, provider);
    }

    @Test
    void preSendRejectionFinalizesPreparedWithoutSentRecordOrBudgetLeak() {
        var calls = context.getBean(TaskModelCalls.class);
        var attempts = context.getBean(ModelAttemptStore.class);
        var budget = context.getBean(RecordingBudget.class);
        var limiter = context.getBean(RecordingLimiter.class);
        var provider = context.getBean(RecordingProvider.class);
        var callRates = new ModelCosting.Rates(new BigDecimal("2"), new BigDecimal("3"), new BigDecimal("1"));
        limiter.window(BASE.plusSeconds(30), BASE.plusSeconds(60));
        provider.respond(invocation -> {
            clock.reset(BASE.plusSeconds(31));
            invocation.verifySendWindow();
            return QaModelCalls.ProviderReply.success("never", ModelBudgetPort.Usage.EMPTY);
        });
        String requestKey = randomRef("pre-send-key");
        var request = qaCall(requestKey, UUID.randomUUID(), callRates, BASE.plusSeconds(120));

        QaModelCalls.CallResult result = calls.call(request, provider);

        UUID callId = UUID.nameUUIDFromBytes(requestKey.getBytes(StandardCharsets.UTF_8));
        UUID taskId = provider.invocations.getFirst().taskId();
        assertThat(result.callId()).isEqualTo(callId);
        assertThat(result.state()).isEqualTo(QaModelCalls.CallState.NOT_SENT);
        assertThat(result.outcome()).isEqualTo(ModelUsagePort.Outcome.PREPARED);
        assertThat(result.sent()).isFalse();
        assertThat(result.providerInvoked()).isFalse();
        assertThat(result.errorCode()).isEqualTo("MODEL_SEND_WINDOW_EXPIRED");
        assertThat(result.costPoints()).isNull();
        Map<String, Object> row = attemptRow(callId);
        assertThat(row.get("outcome")).isEqualTo("PREPARED");
        assertThat(row.get("outbound_state")).isEqualTo("AUTHORIZED");
        assertThat(row.get("sent_at")).isNull();
        assertThat(instant(row, "ended_at")).isEqualTo(BASE.plusSeconds(31));
        assertThat(row.get("error_code")).isEqualTo("MODEL_SEND_WINDOW_EXPIRED");
        assertThat(row.get("tokens_in")).isNull();
        assertThat(row.get("actual_cost")).isNull();
        assertThat(budget.authorizationRequests).hasSize(1);
        assertThat(budget.settlements).isEmpty();
        assertThat(budget.releases).singleElement().satisfies(release -> {
            assertThat(release.attemptId()).isEqualTo(callId);
            assertThat(release.basis().kind()).isEqualTo(ModelBudgetPort.ReleaseKind.NO_SEND_OR_NO_CHARGE);
            assertThat(release.basis().proofRef()).isEqualTo("SEND_WINDOW_EXPIRED");
            assertThat(release.basis().reason()).isEqualTo("PRE_SEND_CANCELLED");
        });
        assertThat(limiter.released).containsExactly(callId.toString());
        assertThat(attempts.confirmDispatch(callId, BASE.plusSeconds(32))).isFalse();
        var taskRow = jdbc.queryForMap(
                "SELECT state, ended_at, result_ref FROM public.model_task WHERE id = ?", taskId);
        assertThat(taskRow.get("state")).isEqualTo("FAILED");
        assertThat(instant(taskRow, "ended_at")).isEqualTo(BASE.plusSeconds(31));
        assertThat(taskRow.get("result_ref")).isEqualTo(callId.toString());
        var itemRow = jdbc.queryForMap(
                "SELECT state, attempt_count, result_ref FROM public.model_task_item WHERE task_id = ?", taskId);
        assertThat(itemRow.get("state")).isEqualTo("FAILED");
        assertThat(itemRow.get("attempt_count")).isEqualTo(1);
        assertThat(itemRow.get("result_ref")).isEqualTo(callId.toString());
        assertThat(budget.releases).hasSize(1);
    }

    @Test
    void recoveryRollsBackFailedReleaseThenDistinguishesUnconfirmedFromSentAttempts() {
        var calls = context.getBean(TaskModelCalls.class);
        var tasks = context.getBean(ModelTaskService.class);
        var attempts = context.getBean(ModelAttemptStore.class);
        var budget = context.getBean(RecordingBudget.class);
        var limiter = context.getBean(RecordingLimiter.class);
        var provider = context.getBean(RecordingProvider.class);
        UUID accountId = UUID.randomUUID();
        var callRates = new ModelCosting.Rates(new BigDecimal("2"), new BigDecimal("3"), new BigDecimal("1"));

        var unsentTask = submitAndClaim(tasks, "recover-unsent");
        UUID unsentCall = UUID.randomUUID();
        attempts.prepareAuthorized(preparedCall(unsentCall, unsentTask.id(),
                unsentTask.items().getFirst().id(), unsentTask.executionEpoch(), BASE, unsentCall,
                BASE.plusSeconds(20), callRates, randomRef("unsent-key")),
                authorizationRequest(unsentCall, accountId, "pricing-unsent", BASE.plusSeconds(10),
                        BASE.plusSeconds(20), BASE.plusSeconds(120)), budget);

        var sentTask = submitAndClaim(tasks, "recover-sent");
        UUID sentCall = UUID.randomUUID();
        attempts.prepareAuthorized(preparedCall(sentCall, sentTask.id(), sentTask.items().getFirst().id(),
                sentTask.executionEpoch(), BASE, sentCall, BASE.plusSeconds(20), callRates,
                randomRef("sent-key")), authorizationRequest(sentCall, accountId, "pricing-sent",
                        BASE.plusSeconds(10), BASE.plusSeconds(20), BASE.plusSeconds(120)), budget);
        assertThat(attempts.confirmDispatch(sentCall, BASE)).isTrue();

        var sentStateTask = submitAndClaim(tasks, "recover-sent-state");
        UUID sentStateCall = UUID.randomUUID();
        attempts.prepareAuthorized(preparedCall(sentStateCall, sentStateTask.id(),
                sentStateTask.items().getFirst().id(), sentStateTask.executionEpoch(), BASE, sentStateCall,
                BASE.plusSeconds(20), callRates, randomRef("sent-state-key")),
                authorizationRequest(sentStateCall, accountId, "pricing-sent-state", BASE.plusSeconds(10),
                        BASE.plusSeconds(20), BASE.plusSeconds(120)), budget);
        jdbc.update("UPDATE public.model_attempt SET outbound_state = 'SENT' WHERE call_id = ?", sentStateCall);

        clock.reset(BASE.plusSeconds(120));
        budget.failNextRelease = true;
        assertThatThrownBy(calls::recoverExpired).isInstanceOf(IllegalStateException.class)
                .hasMessage("release rollback");
        assertThat(attemptRow(unsentCall).get("outcome")).isEqualTo("PREPARED");
        assertThat(attemptRow(unsentCall).get("ended_at")).isNull();
        assertThat(attemptRow(sentCall).get("outcome")).isEqualTo("PREPARED");
        assertThat(budget.releases).isEmpty();
        assertThat(jdbc.queryForObject("SELECT state FROM public.model_task WHERE id = ?", String.class,
                unsentTask.id())).isEqualTo("RUNNING");

        assertThat(calls.recoverExpired()).isGreaterThanOrEqualTo(3);
        Map<String, Object> unsent = attemptRow(unsentCall);
        assertThat(unsent.get("outcome")).isEqualTo("UNKNOWN");
        assertThat(unsent.get("error_code")).isEqualTo("MODEL_RECOVERY_UNCONFIRMED");
        assertThat(unsent.get("outbound_state")).isEqualTo("AUTHORIZED");
        assertThat(unsent.get("sent_at")).isNull();
        assertThat(instant(unsent, "ended_at")).isEqualTo(BASE.plusSeconds(120));
        Map<String, Object> sent = attemptRow(sentCall);
        assertThat(sent.get("outcome")).isEqualTo("UNKNOWN");
        assertThat(sent.get("error_code")).isEqualTo("MODEL_RECOVERY_UNKNOWN");
        assertThat(sent.get("outbound_state")).isEqualTo("SENT");
        assertThat(instant(sent, "sent_at")).isEqualTo(BASE);
        Map<String, Object> sentState = attemptRow(sentStateCall);
        assertThat(sentState.get("outcome")).isEqualTo("UNKNOWN");
        assertThat(sentState.get("error_code")).isEqualTo("MODEL_RECOVERY_UNKNOWN");
        assertThat(sentState.get("sent_at")).isNull();
        assertThat(budget.releases).filteredOn(release -> release.attemptId().equals(unsentCall))
                .singleElement().satisfies(release -> {
                    assertThat(release.basis().proofRef()).isEqualTo("EXPIRED_UNCONFIRMED_SEND");
                    assertThat(release.basis().reason()).isEqualTo("MODEL_RECOVERY_UNCONFIRMED");
                });
        assertThat(budget.releases).filteredOn(release -> release.attemptId().equals(sentCall))
                .singleElement().satisfies(release -> {
                    assertThat(release.basis().proofRef()).isEqualTo("EXPIRED_EXECUTION");
                    assertThat(release.basis().reason()).isEqualTo("MODEL_RECOVERY_UNKNOWN");
                });
        assertThat(budget.settlements).isEmpty();
        assertThat(provider.invocations).isEmpty();
        assertThat(limiter.requests).isEmpty();
        int releasesAfterRecovery = budget.releases.size();
        calls.recoverExpired();
        assertThat(budget.releases).hasSize(releasesAfterRecovery);
    }

    private void verifyUnsentRecovery(ModelTaskService tasks, ModelAttemptStore attempts, UUID accountId,
            ModelCosting.Rates callRates, RecordingBudget budget, TaskModelCalls calls,
            RecordingLimiter limiter, RecordingProvider provider) {
        clock.reset(BASE);
        budget.reset();
        limiter.reset();
        provider.reset();
        var recoveryTask = submitAndClaim(tasks, "recovery");
        UUID recoveryCallId = UUID.randomUUID();
        var recoveryPrepared = preparedCall(recoveryCallId, recoveryTask.id(), recoveryTask.items().getFirst().id(),
                recoveryTask.executionEpoch(), BASE, recoveryCallId, BASE.plusSeconds(20), callRates,
                randomRef("recovery-key"));
        var recoveryRequest = authorizationRequest(recoveryCallId, accountId,
                "pricing-recovery", BASE.plusSeconds(10), BASE.plusSeconds(20), BASE.plusSeconds(120));
        attempts.prepareAuthorized(recoveryPrepared, recoveryRequest, budget);
        assertThat(attemptRow(recoveryCallId).get("outcome")).isEqualTo("PREPARED");
        assertThat(budget.authorizationRequests).hasSize(1);

        clock.reset(BASE.plusSeconds(120));
        assertThat(calls.recoverExpired()).isPositive();
        Map<String, Object> recovered = attemptRow(recoveryCallId);
        assertThat(recovered.get("outcome")).isEqualTo("UNKNOWN");
        assertThat(recovered.get("error_code")).isEqualTo("MODEL_RECOVERY_UNCONFIRMED");
        assertThat(recovered.get("outbound_state")).isEqualTo("AUTHORIZED");
        assertThat(recovered.get("sent_at")).isNull();
        assertThat(instant(recovered, "ended_at")).isEqualTo(BASE.plusSeconds(120));
        assertThat(recovered.get("tokens_in")).isNull();
        var recoveredTaskRow = jdbc.queryForMap(
                "SELECT state, ended_at, result_ref FROM public.model_task WHERE id = ?", recoveryTask.id());
        assertThat(recoveredTaskRow.get("state")).isEqualTo("FAILED");
        assertThat(instant(recoveredTaskRow, "ended_at")).isEqualTo(BASE.plusSeconds(120));
        assertThat(recoveredTaskRow.get("result_ref")).isEqualTo(recoveryCallId.toString());
        var recoveredItemRow = jdbc.queryForMap(
                "SELECT state, attempt_count, result_ref FROM public.model_task_item WHERE id = ?",
                recoveryTask.items().getFirst().id());
        assertThat(recoveredItemRow.get("state")).isEqualTo("FAILED");
        assertThat(recoveredItemRow.get("attempt_count")).isEqualTo(1);
        assertThat(recoveredItemRow.get("result_ref")).isEqualTo(recoveryCallId.toString());
        assertThat(budget.settlements).isEmpty();
        assertThat(budget.releases).filteredOn(release -> release.attemptId().equals(recoveryCallId))
                .singleElement().satisfies(release -> {
                    assertThat(release.basis().kind()).isEqualTo(ModelBudgetPort.ReleaseKind.RECOVERY_FAILURE);
                    assertThat(release.basis().proofRef()).isEqualTo("EXPIRED_UNCONFIRMED_SEND");
                    assertThat(release.basis().reason()).isEqualTo("MODEL_RECOVERY_UNCONFIRMED");
                });
        assertThat(attempts.confirmDispatch(recoveryCallId, BASE.plusSeconds(120))).isFalse();
        assertThat(provider.invocations).isEmpty();
        assertThat(limiter.requests).isEmpty();
        calls.recoverExpired();
        assertThat(budget.releases).filteredOn(release -> release.attemptId().equals(recoveryCallId)).hasSize(1);
        assertThatThrownBy(() -> attempts.prepareAuthorized(recoveryPrepared, recoveryRequest, budget))
                .isInstanceOf(ModelCallRejectedException.class)
                .hasMessage("DUPLICATE_CALL");
        assertThat(budget.authorizationRequests).hasSize(1);
    }

    private static QaModelCalls.QaCall qaCall(String requestKey, UUID answerVersionId, ModelCosting.Rates rates,
            Instant deadline) {
        return new QaModelCalls.QaCall(null, null, UUID.randomUUID(), null, 0L, answerVersionId,
                UUID.randomUUID(), randomRef("caller"), randomRef("business"), "QA_GENERATE", "dashscope",
                "qwen", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION,
                ModelBudgetPort.Actor.account(UUID.randomUUID()), "pricing-v1", rates, 1000L, deadline,
                requestKey, 1, null);
    }

    private static ModelTask submitAndClaim(ModelTaskService tasks, String prefix) {
        var task = tasks.submit(new ModelTaskService.NewTask(randomRef(prefix + "-caller"), UUID.randomUUID(),
                randomRef(prefix + "-business"), ModelUsagePort.Operation.GENERATION, "QA_GENERATE", "dashscope",
                "qwen", BASE.plusSeconds(120), randomRef(prefix + "-hash"),
                List.of(new ModelTaskService.NewItem(randomRef(prefix + "-input")))));
        return tasks.claim(task.id()).orElseThrow();
    }

    private static ModelAttemptStore.PreparedCall preparedCall(UUID callId, UUID taskId, UUID itemId,
            long executionEpoch, Instant startedAt, UUID permitRef, Instant permitExpiresAt,
            ModelCosting.Rates rates, String requestKey) {
        String permit = permitRef.toString();
        return new ModelAttemptStore.PreparedCall(callId, taskId, itemId, UUID.randomUUID(), executionEpoch,
                "dashscope", "qwen", ModelUsagePort.Operation.GENERATION, ModelUsagePort.Purpose.QA_GENERATION,
                startedAt, 1, null, null, requestKey, permit, permitExpiresAt, rates);
    }

    private static ModelBudgetPort.AuthorizationRequest authorizationRequest(UUID callId, UUID accountId,
            String pricingVersion, Instant sendBefore, Instant permitExpiresAt, Instant deadline) {
        return new ModelBudgetPort.AuthorizationRequest(callId, ModelBudgetPort.Actor.account(accountId),
                "dashscope", "qwen", ModelUsagePort.Operation.GENERATION,
                ModelUsagePort.Purpose.QA_GENERATION, pricingVersion, 500L, new BigDecimal("0.004500000000"),
                deadline, callId.toString(), permitExpiresAt, sendBefore);
    }

    private static Map<String, Object> attemptRow(UUID callId) {
        return jdbc.queryForMap("""
                SELECT task_id, item_id, answer_version_id, execution_epoch, provider, model, operation, purpose,
                       started_at, outcome, outbound_state, sent_at, ended_at, latency_ms, input_count,
                       tokens_in, tokens_out, total_tokens, cache_hit_input_tokens, provider_request_id,
                       error_code, account_id, budget_mode, pricing_version, estimated_cost, actual_cost,
                       budget_reservation_id, authorized_at, send_before, provider_permit_ref,
                       provider_permit_expires_at, input_credit_rate, output_credit_rate, cache_hit_credit_rate
                FROM public.model_attempt WHERE call_id = ?
                """, callId);
    }

    private static Instant instant(Map<String, Object> row, String column) {
        return ((Timestamp) row.get(column)).toInstant();
    }

    private static Timestamp jdbcTimestamp(Instant value) {
        return Timestamp.from(value);
    }

    private static String randomRef(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }

    private static int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    @Configuration
    @EnableTransactionManagement
    static class TestConfiguration {
        @Bean
        PGSimpleDataSource dataSource() {
            return source;
        }

        @Bean
        JdbcTemplate jdbcTemplate(PGSimpleDataSource dataSource) {
            return new JdbcTemplate(dataSource);
        }

        @Bean
        EntityManagerFactory entityManagerFactory(PGSimpleDataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
            factory.setPackagesToScan("io.github.iy88.project2.search.embedding");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none",
                    "hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect"));
            factory.afterPropertiesSet();
            return factory.getObject();
        }

        @Bean
        EntityManager entityManager(EntityManagerFactory factory) {
            return SharedEntityManagerCreator.createSharedEntityManager(factory);
        }

        @Bean
        PlatformTransactionManager transactionManager(EntityManagerFactory factory, PGSimpleDataSource dataSource) {
            var manager = new JpaTransactionManager(factory);
            manager.setDataSource(dataSource);
            return manager;
        }

        @Bean
        Clock clock() {
            return clock;
        }

        @Bean
        ModelTaskStore modelTaskStore(EntityManager entities) {
            return new JpaModelTaskStore(entities);
        }

        @Bean
        ModelTaskService modelTaskService(ModelTaskStore store, Clock clock) {
            return new ModelTaskService(store, clock, LEASE);
        }

        @Bean
        ModelAttemptStore modelAttemptStore(EntityManager entities) {
            return new JpaModelAttemptStore(entities);
        }

        @Bean
        RecordingBudget recordingBudget(Clock clock) {
            return new RecordingBudget(clock);
        }

        @Bean
        RecordingLimiter recordingLimiter(Clock clock) {
            return new RecordingLimiter(clock);
        }

        @Bean
        RecordingProvider recordingProvider() {
            return new RecordingProvider();
        }

        @Bean
        QaModelCallService qaModelCallService(ModelAttemptStore attempts, RecordingBudget budget,
                RecordingLimiter limiter, Clock clock) {
            return new QaModelCallService(attempts, budget, limiter, "qa-test", clock, Duration.ofSeconds(60));
        }

        @Bean
        TaskModelCalls taskModelCalls(ModelTaskService tasks, QaModelCallService outbound) {
            return new TaskModelCalls(tasks, outbound);
        }
    }

    static final class RecordingBudget implements ModelBudgetPort {
        record ReleaseCall(UUID attemptId, ReleaseBasis basis) { }

        private final Clock clock;
        private final List<AuthorizationRequest> authorizationRequests = new ArrayList<>();
        private final List<Settlement> settlements = new ArrayList<>();
        private final List<ReleaseCall> releases = new ArrayList<>();
        private volatile boolean failNextRelease;

        RecordingBudget(Clock clock) {
            this.clock = clock;
        }

        void reset() {
            authorizationRequests.clear();
            settlements.clear();
            releases.clear();
            failNextRelease = false;
        }

        @Override
        public Decision authorize(AuthorizationRequest request) {
            authorizationRequests.add(request);
            Instant now = clock.instant();
            return new Authorized(new Authorization(request.attemptId(), BudgetMode.STUDENT_OR_TEACHER, false,
                    request.actor().accountId(), request.pricingVersion(), UUID.randomUUID(), 1L, 1L, 1L,
                    null, null, request.estimatedCost(), now, request.sendBefore(), SNAPSHOT_RATES));
        }

        @Override
        public UsageRecord settle(Settlement settlement) {
            settlements.add(settlement);
            return null;
        }

        @Override
        public void release(UUID attemptId, ReleaseBasis basis) {
            if (failNextRelease) {
                failNextRelease = false;
                throw new IllegalStateException("release rollback");
            }
            releases.add(new ReleaseCall(attemptId, basis));
        }
    }

    static final class RecordingProvider implements QaModelCalls.ProviderCallback {
        private final List<QaModelCalls.ProviderInvocation> invocations = new ArrayList<>();
        private Function<QaModelCalls.ProviderInvocation, QaModelCalls.ProviderReply> handler =
                invocation -> QaModelCalls.ProviderReply.success("unexpected", ModelBudgetPort.Usage.EMPTY);

        void reset() {
            invocations.clear();
            handler = invocation -> QaModelCalls.ProviderReply.success("unexpected", ModelBudgetPort.Usage.EMPTY);
        }

        void respond(Function<QaModelCalls.ProviderInvocation, QaModelCalls.ProviderReply> next) {
            handler = next;
        }

        @Override
        public QaModelCalls.ProviderReply invoke(QaModelCalls.ProviderInvocation invocation) {
            invocations.add(invocation);
            return handler.apply(invocation);
        }
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void reset(Instant value) {
            now = value;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
