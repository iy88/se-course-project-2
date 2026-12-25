package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Task submission deduplication, execution generation claims and conditional completion. */
public final class ModelTaskService {
    private final ModelTaskStore store;
    private final Clock clock;
    private final Duration lease;

    public ModelTaskService(ModelTaskStore store, Clock clock, Duration lease) {
        this.store = Objects.requireNonNull(store);
        this.clock = Objects.requireNonNull(clock);
        if (lease == null || lease.isNegative() || lease.isZero()) {
            throw new IllegalArgumentException("Execution lease must be positive");
        }
        this.lease = lease;
    }

    public record NewItem(String inputRef) { }

    public record NewTask(String caller, UUID requestId, String businessRef,
            ModelUsagePort.Operation operation, String stage, String provider, String model, Instant deadline,
            String payloadHash, List<NewItem> items) {
        public NewTask {
            requireFields(caller, requestId, businessRef, operation, provider, model, deadline, payloadHash);
            items = items == null ? List.of() : List.copyOf(items);
            for (NewItem item : items) {
                requireItem(item);
            }
        }
    }

    public ModelTask submit(NewTask request) {
        Optional<ModelTask> existing = store.findByCallerRequest(request.caller(), request.requestId());
        if (existing.isPresent()) {
            return sameOrConflict(existing.get(), request);
        }
        ModelTask task = newTask(request);
        if (!store.insert(task)) {
            ModelTask raced = store.findByCallerRequest(request.caller(), request.requestId())
                    .orElseThrow(() -> new IllegalStateException("Model task acceptance disappeared"));
            return sameOrConflict(raced, request);
        }
        return task;
    }

    private ModelTask newTask(NewTask request) {
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        return new ModelTask(id, request.caller(), request.requestId(), request.businessRef(),
                request.operation(), stageOrDefault(request.stage()), request.provider(), request.model(),
                ModelTask.State.QUEUED, request.deadline(), 0L, 0L, null, null, now, null,
                request.payloadHash(), newItems(id, request.items()));
    }

    private static List<ModelTask.Item> newItems(UUID taskId, List<NewItem> requested) {
        List<ModelTask.Item> items = new java.util.ArrayList<>();
        for (int index = 0; index < requested.size(); index++) {
            items.add(new ModelTask.Item(UUID.randomUUID(), taskId, index, requested.get(index).inputRef(),
                    ModelTask.ItemState.QUEUED, 0, null, null));
        }
        return items;
    }

    private static String stageOrDefault(String stage) {
        return stage == null || stage.isBlank() ? "DEFAULT" : stage;
    }

    private static ModelTask sameOrConflict(ModelTask existing, NewTask request) {
        if (!existing.payloadHash().equals(request.payloadHash())
                || existing.operation() != request.operation()
                || !existing.businessRef().equals(request.businessRef())) {
            throw new IllegalArgumentException("MODEL_TASK_IDEMPOTENCY_CONFLICT");
        }
        return existing;
    }

    private static void requireFields(String caller, UUID requestId, String businessRef,
            ModelUsagePort.Operation operation, String provider, String model, Instant deadline, String payloadHash) {
        requireText(caller, "Model task fields are invalid");
        requirePresent(requestId, "Model task fields are invalid");
        requireText(businessRef, "Model task fields are invalid");
        requirePresent(operation, "Model task fields are invalid");
        requireText(provider, "Model task fields are invalid");
        requireText(model, "Model task fields are invalid");
        requirePresent(deadline, "Model task fields are invalid");
        requireText(payloadHash, "Model task fields are invalid");
    }

    private static void requireItem(NewItem item) {
        if (item == null) {
            throw new IllegalArgumentException("Model task item input reference is required");
        }
        requireText(item.inputRef(), "Model task item input reference is required");
    }

    private static void requireText(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
    }

    private static void requirePresent(Object value, String message) {
        if (value == null) {
            throw new IllegalArgumentException(message);
        }
    }

    public Optional<ModelTask> claim(UUID taskId) {
        Instant now = clock.instant();
        return store.find(taskId).flatMap(task -> {
            Instant deadlined = task.deadline();
            Instant leaseUntil = now.plus(lease);
            Instant executionDeadline = deadlined.isBefore(leaseUntil) ? deadlined : leaseUntil;
            return store.claim(taskId, now, executionDeadline);
        });
    }

    public boolean verifyExecution(UUID taskId, long executionEpoch) {
        return store.verifyExecution(taskId, executionEpoch, clock.instant());
    }

    public boolean complete(UUID taskId, long executionEpoch, ModelTask.State terminalState, String resultRef) {
        if (terminalState == null || terminalState != ModelTask.State.SUCCEEDED
                && terminalState != ModelTask.State.PARTIAL_FAILED && terminalState != ModelTask.State.FAILED) {
            throw new IllegalArgumentException("Completion requires a terminal task state");
        }
        return store.complete(taskId, executionEpoch, terminalState, resultRef, clock.instant());
    }

    boolean cancelledByAttempt(ModelTask claimed, UUID callId) {
        return store.find(claimed.id()).filter(task -> task.executionEpoch() == claimed.executionEpoch()
                && task.state() == ModelTask.State.FAILED && callId.toString().equals(task.resultRef()))
                .isPresent();
    }

    /** Schedules a bounded retry wait at the provider-directed or locally computed instant. */
    public boolean markRetryWait(UUID taskId, long executionEpoch, Instant nextAttemptAt) {
        if (nextAttemptAt == null) {
            throw new IllegalArgumentException("nextAttemptAt is required");
        }
        return store.markRetryWait(taskId, executionEpoch, nextAttemptAt);
    }

    /** Progress projection for internal task diagnostics; item states stay authoritative. */
    public Optional<ModelTaskStatus> status(UUID taskId) {
        if (taskId == null) {
            return Optional.empty();
        }
        return store.find(taskId).map(ModelTaskService::statusOf);
    }

    private static ModelTaskStatus statusOf(ModelTask task) {
        int succeeded = 0;
        int failed = 0;
        String failureCode = null;
        for (ModelTask.Item item : task.items()) {
            if (item == null) {
                continue;
            }
            if (item.itemState() == ModelTask.ItemState.SUCCEEDED) {
                succeeded++;
            } else if (item.itemState() == ModelTask.ItemState.FAILED) {
                failed++;
            }
            if (failureCode == null && item.failureCode() != null && !item.failureCode().isBlank()) {
                failureCode = item.failureCode();
            }
        }
        int total = task.items().size();
        int remaining = Math.max(0, total - succeeded - failed);
        Instant nextRetryAt = task.state() == ModelTask.State.RETRY_WAIT
                ? task.executionDeadline() : null;
        return new ModelTaskStatus(task.state(), total, succeeded, failed, remaining, nextRetryAt,
                failureCode);
    }

    /** Internal progress projection; not a public execution API. */
    public record ModelTaskStatus(ModelTask.State state, int total, int succeeded, int failed,
            int remaining, Instant nextRetryAt, String failureCode) {
        public ModelTaskStatus {
            if (state == null) {
                throw new IllegalArgumentException("A task status requires its state");
            }
            if (total < 0 || succeeded < 0 || failed < 0 || remaining < 0
                    || succeeded + failed + remaining != total) {
                throw new IllegalArgumentException("Task item counts are inconsistent");
            }
        }
    }
}
