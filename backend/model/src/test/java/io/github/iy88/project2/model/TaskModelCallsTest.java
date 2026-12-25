package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.contracts.course.ModelCosting;
import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class TaskModelCallsTest {
    private static final Instant NOW = Instant.parse("2026-12-12T10:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final MemoryTaskStore store = new MemoryTaskStore();
    private final ModelTaskService tasks = new ModelTaskService(store, clock, Duration.ofSeconds(30));

    @Test
    void standardCallUsesStableCallIdentityAndCompletesUnsentTask() {
        AtomicReference<QaModelCalls.QaCall> seen = new AtomicReference<>();
        TaskModelCalls calls = new TaskModelCalls(tasks, new QaModelCalls() {
            @Override
            public CallResult call(QaCall call, ProviderCallback callback) {
                seen.set(call);
                return new CallResult(call.callId(), CallState.PROVIDER_LIMITED,
                        ModelUsagePort.Outcome.PREPARED, false, false, BigDecimal.ZERO,
                        ModelBudgetPort.Usage.EMPTY, null, "MODEL_PROVIDER_RATE_LIMITED", true,
                        NOW.plusSeconds(5), null);
            }

            @Override
            public CallResult callStreamingTask(QaCall call, ProviderCallback callback) {
                return call(call, callback);
            }

            @Override
            public int recoverExpired() {
                return 0;
            }
        });
        String requestKey = "qa:generation:plan:1";
        var result = calls.call(request(requestKey), invocation -> {
            throw new AssertionError("provider must not be invoked when not sent");
        });

        UUID expectedCallId = UUID.nameUUIDFromBytes(requestKey.getBytes(StandardCharsets.UTF_8));
        assertThat(result.callId()).isEqualTo(expectedCallId);
        assertThat(seen.get().callId()).isEqualTo(expectedCallId);
        assertThat(seen.get().retryOfCallId()).isEqualTo(UUID.fromString("60000000-0000-4000-8000-000000000009"));
        ModelTask task = store.tasks.values().iterator().next();
        assertThat(task.state()).isEqualTo(ModelTask.State.FAILED);
        assertThat(task.resultRef()).isNull();
        assertThat(task.items()).singleElement().satisfies(item ->
                assertThat(item.inputRef()).isEqualTo("61000000-0000-4000-8000-000000000001"));
    }

    @Test
    void boundLogicalBatchItemReusesProvidedTaskItemAndCallIdentity() {
        ModelTask batch = tasks.submit(new ModelTaskService.NewTask("qa", UUID.randomUUID(), "batch",
                ModelUsagePort.Operation.EMBEDDING, "EMBED", "dashscope", "embed",
                NOW.plusSeconds(120), "batch-hash", List.of(
                        new ModelTaskService.NewItem("input-1"),
                        new ModelTaskService.NewItem("input-2"))));
        ModelTask claimed = tasks.claim(batch.id()).orElseThrow();
        UUID itemId = claimed.items().get(1).id();
        UUID callId = UUID.fromString("61000000-0000-4000-8000-00000000000a");
        AtomicReference<QaModelCalls.QaCall> seen = new AtomicReference<>();
        TaskModelCalls calls = new TaskModelCalls(tasks, new QaModelCalls() {
            @Override
            public CallResult call(QaCall call, ProviderCallback callback) {
                seen.set(call);
                return new CallResult(call.callId(), CallState.SUCCEEDED,
                        ModelUsagePort.Outcome.SUCCEEDED, true, true, BigDecimal.ZERO,
                        ModelBudgetPort.Usage.EMPTY, "provider-request", null, false, null, null);
            }

            @Override
            public CallResult callStreamingTask(QaCall call, ProviderCallback callback) {
                return call(call, callback);
            }

            @Override
            public int recoverExpired() {
                return 0;
            }
        });

        QaModelCalls.QaCall request = new QaModelCalls.QaCall(batch.id(), itemId, callId, null,
                claimed.executionEpoch(), UUID.fromString("61000000-0000-4000-8000-000000000001"),
                UUID.randomUUID(), "qa", "batch", "EMBED", "dashscope", "embed",
                ModelUsagePort.Operation.EMBEDDING, ModelUsagePort.Purpose.QA_QUERY,
                ModelBudgetPort.Actor.system(), "price", new ModelCosting.Rates(BigDecimal.ONE,
                        BigDecimal.ONE, BigDecimal.ONE), 10L, NOW.plusSeconds(60), "key-bound", 1, null);
        var result = calls.call(request, invocation -> QaModelCalls.ProviderReply.success(null,
                ModelBudgetPort.Usage.EMPTY));

        assertThat(result.succeeded()).isTrue();
        assertThat(seen.get().taskId()).isEqualTo(batch.id());
        assertThat(seen.get().itemId()).isEqualTo(itemId);
        assertThat(seen.get().callId()).isEqualTo(callId);
        assertThat(seen.get().executionEpoch()).isEqualTo(claimed.executionEpoch());
        assertThat(store.tasks).hasSize(1);
        assertThat(tasks.status(batch.id()).orElseThrow().total()).isEqualTo(2);
    }

    @Test
    void taskUpdateFailureCannotReturnProviderSuccess() {
        store.rejectCompletion = true;
        TaskModelCalls calls = new TaskModelCalls(tasks, recording(new AtomicReference<>()));
        var request = request("qa:task:rejected");
        assertThatThrownBy(() -> calls.call(request, invocation ->
                QaModelCalls.ProviderReply.success("response", ModelBudgetPort.Usage.EMPTY)))
                .isInstanceOf(IllegalStateException.class).hasMessage("MODEL_TASK_RECORD_FAILED");
    }

    @Test
    void titleRecoveryAndProviderUseTheSamePersistedCallId() {
        AtomicReference<QaModelCalls.QaCall> seen = new AtomicReference<>();
        TaskModelCalls calls = new TaskModelCalls(tasks, recording(seen));
        var plan = request("qa:title:session");
        var title = new QaModelCalls.QaCall(null, null, plan.callId(), null, 1, plan.answerVersionId(),
                plan.requestId(), plan.caller(), plan.businessRef(), "TITLE", plan.provider(), plan.model(),
                plan.operation(), ModelUsagePort.Purpose.QA_TITLE, plan.actor(), plan.pricingVersion(),
                plan.rates(), plan.estimatedTokens(), plan.deadline(), plan.requestKey(), 2, null);
        var result = calls.call(title, invocation -> QaModelCalls.ProviderReply.success(
                "provider-request", ModelBudgetPort.Usage.EMPTY));
        assertThat(seen.get().callId()).isEqualTo(title.callId());
        assertThat(result.callId()).isEqualTo(title.callId());
        assertThat(store.tasks.get(seen.get().taskId()).resultRef()).isEqualTo(title.callId().toString());
    }

    @Test
    void forwardedCallBoundsDeadlineByClaimedExecutionLease() {
        AtomicReference<QaModelCalls.QaCall> seen = new AtomicReference<>();
        TaskModelCalls calls = new TaskModelCalls(tasks, recording(seen));
        QaModelCalls.QaCall request = request("qa:generation:plan:lease-bound");

        calls.call(request, invocation -> QaModelCalls.ProviderReply.success(
                "provider-request", ModelBudgetPort.Usage.EMPTY));

        assertThat(request.deadline()).isEqualTo(NOW.plusSeconds(60));
        assertThat(seen.get().deadline()).isEqualTo(NOW.plusSeconds(30));
    }

    @Test
    void forwardedCallKeepsEarlierTaskDeadlineThanLease() {
        AtomicReference<QaModelCalls.QaCall> seen = new AtomicReference<>();
        TaskModelCalls calls = new TaskModelCalls(tasks, recording(seen));
        QaModelCalls.QaCall request = request("qa:generation:plan:task-deadline", NOW.plusSeconds(10));

        calls.call(request, invocation -> QaModelCalls.ProviderReply.success(
                "provider-request", ModelBudgetPort.Usage.EMPTY));

        assertThat(seen.get().deadline()).isEqualTo(NOW.plusSeconds(10));
    }

    private static QaModelCalls recording(AtomicReference<QaModelCalls.QaCall> seen) {
        return new QaModelCalls() {
            @Override
            public CallResult call(QaCall call, ProviderCallback callback) {
                seen.set(call);
                return new CallResult(call.callId(), CallState.SUCCEEDED,
                        ModelUsagePort.Outcome.SUCCEEDED, true, true, BigDecimal.ZERO,
                        ModelBudgetPort.Usage.EMPTY, "provider-request", null, false, null, null);
            }

            @Override
            public CallResult callStreamingTask(QaCall call, ProviderCallback callback) {
                return call(call, callback);
            }

            @Override
            public int recoverExpired() {
                return 0;
            }
        };
    }

    private static QaModelCalls.QaCall request(String requestKey) {
        return request(requestKey, NOW.plusSeconds(60));
    }

    private static QaModelCalls.QaCall request(String requestKey, Instant deadline) {
        return new QaModelCalls.QaCall(null, null, UUID.randomUUID(),
                UUID.fromString("60000000-0000-4000-8000-000000000009"), 1L,
                UUID.fromString("61000000-0000-4000-8000-000000000001"), UUID.randomUUID(), "qa",
                "generation-1", "PLAN", "dashscope", "qwen", ModelUsagePort.Operation.GENERATION,
                ModelUsagePort.Purpose.QA_PLAN, ModelBudgetPort.Actor.system(), "price",
                new ModelCosting.Rates(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE), 10L,
                deadline, requestKey, 2, null);
    }

    private static final class MemoryTaskStore implements ModelTaskStore {
        private boolean rejectCompletion;
        private final Map<UUID, ModelTask> tasks = new HashMap<>();

        @Override
        public boolean insert(ModelTask task) {
            if (tasks.values().stream().anyMatch(existing -> existing.caller().equals(task.caller())
                    && existing.requestId().equals(task.requestId()))) {
                return false;
            }
            tasks.put(task.id(), task);
            return true;
        }

        @Override
        public Optional<ModelTask> find(UUID taskId) {
            return Optional.ofNullable(tasks.get(taskId));
        }

        @Override
        public Optional<ModelTask> findByCallerRequest(String caller, UUID requestId) {
            return tasks.values().stream().filter(task -> task.caller().equals(caller)
                    && task.requestId().equals(requestId)).findFirst();
        }

        @Override
        public Optional<ModelTask> claim(UUID taskId, Instant now, Instant executionDeadline) {
            ModelTask task = tasks.get(taskId);
            if (task == null || task.terminal() || task.state() != ModelTask.State.QUEUED
                    || !now.isBefore(task.deadline())) {
                return Optional.empty();
            }
            ModelTask claimed = new ModelTask(task.id(), task.caller(), task.requestId(), task.businessRef(),
                    task.operation(), task.stage(), task.provider(), task.model(), ModelTask.State.RUNNING,
                    task.deadline(), task.dispatchNo() + 1, task.executionEpoch() + 1, executionDeadline,
                    task.resultRef(), task.createdAt(), null, task.payloadHash(), task.items());
            tasks.put(taskId, claimed);
            return Optional.of(claimed);
        }

        @Override
        public boolean verifyExecution(UUID taskId, long executionEpoch, Instant now) {
            ModelTask task = tasks.get(taskId);
            return task != null && task.executionEpoch() == executionEpoch && !task.terminal()
                    && now.isBefore(task.deadline());
        }

        @Override
        public boolean complete(UUID taskId, long executionEpoch, ModelTask.State state, String resultRef,
                Instant endedAt) {
            if (rejectCompletion) {
                return false;
            }
            ModelTask task = tasks.get(taskId);
            if (task == null) {
                return false;
            }
            if (task.terminal()) {
                return task.state() == state && java.util.Objects.equals(task.resultRef(), resultRef);
            }
            if (task.executionEpoch() != executionEpoch) {
                return false;
            }
            tasks.put(taskId, new ModelTask(task.id(), task.caller(), task.requestId(), task.businessRef(),
                    task.operation(), task.stage(), task.provider(), task.model(), state, task.deadline(),
                    task.dispatchNo(), task.executionEpoch(), task.executionDeadline(), resultRef,
                    task.createdAt(), endedAt, task.payloadHash(), task.items()));
            return true;
        }

        @Override
        public boolean markRetryWait(UUID taskId, long executionEpoch, Instant nextAttemptAt) {
            ModelTask task = tasks.get(taskId);
            if (task == null || task.executionEpoch() != executionEpoch || task.terminal()) {
                return false;
            }
            tasks.put(taskId, new ModelTask(task.id(), task.caller(), task.requestId(), task.businessRef(),
                    task.operation(), task.stage(), task.provider(), task.model(),
                    ModelTask.State.RETRY_WAIT, task.deadline(), task.dispatchNo(), task.executionEpoch(),
                    nextAttemptAt, task.resultRef(), task.createdAt(), null, task.payloadHash(),
                    task.items()));
            return true;
        }
    }
}
