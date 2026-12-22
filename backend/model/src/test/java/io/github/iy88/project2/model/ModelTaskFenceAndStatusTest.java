package io.github.iy88.project2.model;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class ModelTaskFenceAndStatusTest {
    private static final Instant NOW = Instant.parse("2026-12-10T10:00:00Z");
    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);
    private final Clock clock = new Clock() {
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
            return now.get();
        }
    };
    private final FencedTaskStore store = new FencedTaskStore();
    private final ModelTaskService service = new ModelTaskService(store, clock, Duration.ofSeconds(30));

    @Test
    void retryWaitIsNotClaimableBeforeNextAttemptTime() {
        ModelTask task = submit("retry-fence");
        ModelTask first = service.claim(task.id()).orElseThrow();
        assertThat(service.markRetryWait(task.id(), first.executionEpoch(), NOW.plusSeconds(7))).isTrue();
        assertThat(store.find(task.id()).orElseThrow().executionDeadline()).isEqualTo(NOW.plusSeconds(7));

        assertThat(service.claim(task.id())).isEmpty();
        now.set(NOW.plusSeconds(6));
        assertThat(service.claim(task.id())).isEmpty();
        now.set(NOW.plusSeconds(7));
        ModelTask second = service.claim(task.id()).orElseThrow();
        assertThat(second.executionEpoch()).isEqualTo(2);
        assertThat(second.dispatchNo()).isEqualTo(2);
    }

    @Test
    void lateCompletionRejectsNewWriteButAllowsEqualReplay() {
        ModelTask task = submit("late-complete");
        ModelTask claimed = service.claim(task.id()).orElseThrow();
        now.set(NOW.plusSeconds(31));
        assertThat(service.complete(task.id(), claimed.executionEpoch(), ModelTask.State.SUCCEEDED,
                "result-1")).isFalse();
        assertThat(store.find(task.id()).orElseThrow().state()).isEqualTo(ModelTask.State.RUNNING);

        now.set(NOW.plusSeconds(5));
        assertThat(service.complete(task.id(), claimed.executionEpoch(), ModelTask.State.SUCCEEDED,
                "result-1")).isTrue();
        now.set(NOW.plusSeconds(50));
        assertThat(service.complete(task.id(), claimed.executionEpoch(), ModelTask.State.SUCCEEDED,
                "result-1")).isTrue();
        assertThat(service.complete(task.id(), claimed.executionEpoch(), ModelTask.State.FAILED,
                "result-1")).isFalse();
    }

    @Test
    void statusProjectsItemProgressAndRetryTimeWithoutNewExecutionApi() {
        ModelTask task = service.submit(new ModelTaskService.NewTask("qa", UUID.randomUUID(),
                "business-status", ModelUsagePort.Operation.GENERATION, "GENERATE", "dashscope", "qwen",
                NOW.plusSeconds(120), "hash", List.of(
                        new ModelTaskService.NewItem("input-1"),
                        new ModelTaskService.NewItem("input-2"),
                        new ModelTaskService.NewItem("input-3"))));
        assertThat(service.status(task.id()).orElseThrow()).isEqualTo(
                new ModelTaskService.ModelTaskStatus(ModelTask.State.QUEUED, 3, 0, 0, 3, null, null));

        ModelTask claimed = service.claim(task.id()).orElseThrow();
        UUID firstItem = claimed.items().get(0).id();
        UUID secondItem = claimed.items().get(1).id();
        UUID thirdItem = claimed.items().get(2).id();
        store.updateItem(firstItem, ModelTask.ItemState.SUCCEEDED, "first-ok", null);
        store.updateItem(secondItem, ModelTask.ItemState.FAILED, null, "PROVIDER_FAILED");
        ModelTaskService.ModelTaskStatus partial = service.status(task.id()).orElseThrow();
        assertThat(partial.state()).isEqualTo(ModelTask.State.RUNNING);
        assertThat(partial.total()).isEqualTo(3);
        assertThat(partial.succeeded()).isEqualTo(1);
        assertThat(partial.failed()).isEqualTo(1);
        assertThat(partial.remaining()).isEqualTo(1);
        assertThat(partial.failureCode()).isEqualTo("PROVIDER_FAILED");

        store.updateItem(thirdItem, ModelTask.ItemState.SUCCEEDED, "third-ok", null);
        now.set(NOW.plusSeconds(2));
        assertThat(service.markRetryWait(task.id(), claimed.executionEpoch(), NOW.plusSeconds(20))).isTrue();
        ModelTaskService.ModelTaskStatus waiting = service.status(task.id()).orElseThrow();
        assertThat(waiting.state()).isEqualTo(ModelTask.State.RETRY_WAIT);
        assertThat(waiting.nextRetryAt()).isEqualTo(NOW.plusSeconds(20));
        assertThat(service.status(UUID.randomUUID())).isEmpty();
    }

    private ModelTask submit(String prefix) {
        return service.submit(new ModelTaskService.NewTask("qa", UUID.randomUUID(), prefix,
                ModelUsagePort.Operation.GENERATION, "GENERATE", "dashscope", "qwen",
                NOW.plusSeconds(120), "hash-" + prefix,
                List.of(new ModelTaskService.NewItem("input-1"))));
    }

    private static final class FencedTaskStore implements ModelTaskStore {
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
            if (task.state() == ModelTask.State.RETRY_WAIT
                    && (task.executionDeadline() == null || task.executionDeadline().isAfter(now))) {
                return Optional.empty();
            }
            if (task.state() == ModelTask.State.RUNNING
                    && task.executionDeadline() != null && task.executionDeadline().isAfter(now)) {
                return Optional.empty();
            }
            if (task.state() != ModelTask.State.QUEUED && task.state() != ModelTask.State.RETRY_WAIT
                    && !(task.state() == ModelTask.State.RUNNING
                            && (task.executionDeadline() == null
                                    || !task.executionDeadline().isAfter(now)))) {
                return Optional.empty();
            }
            ModelTask claimed = with(task, ModelTask.State.RUNNING, task.dispatchNo() + 1,
                    task.executionEpoch() + 1, executionDeadline, task.resultRef(), task.endedAt(),
                    task.items());
            tasks.put(taskId, claimed);
            return Optional.of(claimed);
        }

        @Override
        public boolean verifyExecution(UUID taskId, long executionEpoch, Instant now) {
            ModelTask task = tasks.get(taskId);
            return task != null && task.executionEpoch() == executionEpoch && !task.terminal()
                    && now.isBefore(task.deadline())
                    && (task.executionDeadline() == null || task.executionDeadline().isAfter(now));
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
            if (task.executionEpoch() != executionEpoch || !endedAt.isBefore(task.deadline())
                    || task.executionDeadline() != null && !endedAt.isBefore(task.executionDeadline())) {
                return false;
            }
            tasks.put(taskId, with(task, state, task.dispatchNo(), task.executionEpoch(),
                    task.executionDeadline(), resultRef, endedAt, task.items()));
            return true;
        }

        @Override
        public boolean markRetryWait(UUID taskId, long executionEpoch, Instant nextAttemptAt) {
            ModelTask task = tasks.get(taskId);
            if (task == null || task.executionEpoch() != executionEpoch || task.terminal()
                    || !nextAttemptAt.isBefore(task.deadline())) {
                return false;
            }
            tasks.put(taskId, with(task, ModelTask.State.RETRY_WAIT, task.dispatchNo(),
                    task.executionEpoch(), nextAttemptAt, task.resultRef(), null, task.items()));
            return true;
        }

        void updateItem(UUID itemId, ModelTask.ItemState state, String resultRef, String failureCode) {
            for (Map.Entry<UUID, ModelTask> entry : tasks.entrySet()) {
                ModelTask task = entry.getValue();
                List<ModelTask.Item> changed = new ArrayList<>(task.items());
                boolean found = false;
                for (int index = 0; index < changed.size(); index++) {
                    ModelTask.Item item = changed.get(index);
                    if (item.id().equals(itemId)) {
                        changed.set(index, new ModelTask.Item(item.id(), item.taskId(), item.ordinal(),
                                item.inputRef(), state, item.attemptCount() + 1, resultRef, failureCode));
                        found = true;
                    }
                }
                if (found) {
                    entry.setValue(with(task, task.state(), task.dispatchNo(), task.executionEpoch(),
                            task.executionDeadline(), task.resultRef(), task.endedAt(), List.copyOf(changed)));
                    return;
                }
            }
            throw new IllegalArgumentException("unknown item " + itemId);
        }

        private static ModelTask with(ModelTask task, ModelTask.State state, long dispatchNo,
                long executionEpoch, Instant executionDeadline, String resultRef, Instant endedAt,
                List<ModelTask.Item> items) {
            return new ModelTask(task.id(), task.caller(), task.requestId(), task.businessRef(),
                    task.operation(), task.stage(), task.provider(), task.model(), state, task.deadline(),
                    dispatchNo, executionEpoch, executionDeadline, resultRef, task.createdAt(), endedAt,
                    task.payloadHash(), items);
        }
    }
}
