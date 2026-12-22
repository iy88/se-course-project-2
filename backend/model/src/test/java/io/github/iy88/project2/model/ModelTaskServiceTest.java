package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelTaskServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);
    private final FakeTaskStore store = new FakeTaskStore();
    private final ModelTaskService service = new ModelTaskService(store, clock, Duration.ofSeconds(30));

    @Test
    void submitIsIdempotentAndRejectsConflictingPayload() {
        var request = new ModelTaskService.NewTask("qa", UUID.randomUUID(), "business-1",
                ModelUsagePort.Operation.GENERATION, "GENERATE", "dashscope", "qwen", NOW.plusSeconds(60),
                "hash-1", List.of(new ModelTaskService.NewItem("input-1")));
        var first = service.submit(request);
        var replay = service.submit(request);
        assertThat(replay.id()).isEqualTo(first.id());
        assertThat(first.items()).hasSize(1);
        assertThat(first.state()).isEqualTo(ModelTask.State.QUEUED);

        var conflict = new ModelTaskService.NewTask("qa", request.requestId(), "business-1",
                ModelUsagePort.Operation.GENERATION, "GENERATE", "dashscope", "qwen", NOW.plusSeconds(60),
                "hash-2", List.of(new ModelTaskService.NewItem("input-1")));
        assertThatThrownBy(() -> service.submit(conflict)).hasMessage("MODEL_TASK_IDEMPOTENCY_CONFLICT");
    }

    @Test
    void claimAdvancesEpochAndStaleExecutionCannotComplete() {
        var task = service.submit(new ModelTaskService.NewTask("qa", UUID.randomUUID(), "business-2",
                ModelUsagePort.Operation.GENERATION, "GENERATE", "dashscope", "qwen", NOW.plusSeconds(60),
                "hash-1", List.of(new ModelTaskService.NewItem("input-1"))));
        var claimed = service.claim(task.id()).orElseThrow();
        assertThat(claimed.executionEpoch()).isOne();
        assertThat(claimed.dispatchNo()).isOne();
        assertThat(service.verifyExecution(task.id(), claimed.executionEpoch())).isTrue();
        assertThat(service.complete(task.id(), claimed.executionEpoch(), ModelTask.State.SUCCEEDED, "result-1"))
                .isTrue();
        assertThat(service.complete(task.id(), claimed.executionEpoch(), ModelTask.State.SUCCEEDED, "result-1"))
                .isTrue();
        assertThat(service.complete(task.id(), claimed.executionEpoch(), ModelTask.State.FAILED, "other"))
                .isFalse();
        assertThat(service.claim(task.id())).isEmpty();
    }

    @Test
    void rejectsMissingFieldsAndInvalidItems() {
        assertThatThrownBy(() -> new ModelTaskService.NewTask(" ", UUID.randomUUID(), "business-1",
                ModelUsagePort.Operation.GENERATION, "GENERATE", "dashscope", "qwen", NOW.plusSeconds(60),
                "hash-1", List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Model task fields are invalid");
        assertThatThrownBy(() -> new ModelTaskService.NewTask("qa", UUID.randomUUID(), "business-1",
                ModelUsagePort.Operation.GENERATION, "GENERATE", "dashscope", "qwen", NOW.plusSeconds(60),
                "hash-1", List.of(new ModelTaskService.NewItem(" "))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Model task item input reference is required");
    }

    private static final class FakeTaskStore implements ModelTaskStore {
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
            if (task == null || task.terminal() || !now.isBefore(task.deadline())) {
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
                    task.operation(), task.stage(), task.provider(), task.model(), ModelTask.State.RETRY_WAIT,
                    task.deadline(), task.dispatchNo(), task.executionEpoch(), nextAttemptAt, task.resultRef(),
                    task.createdAt(), null, task.payloadHash(), task.items()));
            return true;
        }
    }
}
