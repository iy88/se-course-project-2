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
            if (caller == null || caller.isBlank() || requestId == null || businessRef == null
                    || businessRef.isBlank() || operation == null || provider == null || provider.isBlank()
                    || model == null || model.isBlank() || deadline == null || payloadHash == null
                    || payloadHash.isBlank()) {
                throw new IllegalArgumentException("Model task fields are invalid");
            }
            items = items == null ? List.of() : List.copyOf(items);
            for (NewItem item : items) {
                if (item == null || item.inputRef() == null || item.inputRef().isBlank()) {
                    throw new IllegalArgumentException("Model task item input reference is required");
                }
            }
        }
    }

    public ModelTask submit(NewTask request) {
        Optional<ModelTask> existing = store.findByCallerRequest(request.caller(), request.requestId());
        if (existing.isPresent()) {
            return sameOrConflict(existing.get(), request);
        }
        UUID id = UUID.randomUUID();
        Instant now = clock.instant();
        List<ModelTask.Item> items = new java.util.ArrayList<>();
        for (int index = 0; index < request.items().size(); index++) {
            items.add(new ModelTask.Item(UUID.randomUUID(), id, index, request.items().get(index).inputRef(),
                    ModelTask.ItemState.QUEUED, 0, null, null));
        }
        ModelTask task = new ModelTask(id, request.caller(), request.requestId(), request.businessRef(),
                request.operation(), request.stage() == null || request.stage().isBlank() ? "DEFAULT"
                        : request.stage(), request.provider(), request.model(), ModelTask.State.QUEUED,
                request.deadline(), 0L, 0L, null, null, now, null, request.payloadHash(), items);
        if (!store.insert(task)) {
            ModelTask raced = store.findByCallerRequest(request.caller(), request.requestId())
                    .orElseThrow(() -> new IllegalStateException("Model task acceptance disappeared"));
            return sameOrConflict(raced, request);
        }
        return task;
    }

    private static ModelTask sameOrConflict(ModelTask existing, NewTask request) {
        if (!existing.payloadHash().equals(request.payloadHash())
                || existing.operation() != request.operation()
                || !existing.businessRef().equals(request.businessRef())) {
            throw new IllegalArgumentException("MODEL_TASK_IDEMPOTENCY_CONFLICT");
        }
        return existing;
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

    public boolean markRetryWait(UUID taskId, long executionEpoch) {
        return store.markRetryWait(taskId, executionEpoch, clock.instant());
    }

}
