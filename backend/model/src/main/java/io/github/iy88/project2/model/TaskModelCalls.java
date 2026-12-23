package io.github.iy88.project2.model;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Bind each QA stage to a durable task and one stable outbound identity across delivery replays. */
public record TaskModelCalls(ModelTaskService tasks, QaModelCalls outbound) implements QaModelCalls {
    public TaskModelCalls {
        if (tasks == null || outbound == null) {
            throw new IllegalArgumentException("TaskModelCalls requires task and outbound services");
        }
    }

    @Override
    public CallResult call(QaCall request, ProviderCallback callback) {
        if (request == null || callback == null) {
            throw new IllegalArgumentException("A model call requires a request and callback");
        }
        UUID key = UUID.nameUUIDFromBytes(request.requestKey().getBytes(StandardCharsets.UTF_8));
        if (hasTaskBinding(request)) {
            return outbound.call(boundCall(request, key), callback);
        }
        TaskCall prepared = createTaskCall(request, key);
        CallResult result = outbound.call(prepared.call(), callback);
        if (singleItem(prepared.task())) {
            completeFallback(prepared.task(), prepared.task().executionEpoch(), key, result);
        }
        return result;
    }

    private static boolean hasTaskBinding(QaCall request) {
        return request.taskId() != null || request.itemId() != null;
    }

    @Override
    public CallResult callStreamingTask(QaCall request, ProviderCallback callback) {
        return outbound.callStreamingTask(request, callback);
    }

    private static QaCall boundCall(QaCall request, UUID key) {
        if (request.taskId() == null || request.itemId() == null) {
            throw new IllegalArgumentException("A bound call requires both taskId and itemId");
        }
        if (request.executionEpoch() <= 0) {
            throw new IllegalArgumentException("A bound call requires its execution epoch");
        }
        UUID callId = request.callId() != null ? request.callId() : key;
        return callOf(request, request.taskId(), request.itemId(), callId, request.executionEpoch(),
                request.deadline());
    }

    private TaskCall createTaskCall(QaCall request, UUID key) {
        ModelTask submitted = tasks.submit(new ModelTaskService.NewTask(request.caller(), key,
                request.businessRef(), request.operation(), request.stage(), request.provider(),
                request.model(), request.deadline(), request.requestKey(),
                List.of(new ModelTaskService.NewItem(inputRef(request)))));
        ModelTask claimed = tasks.claim(submitted.id())
                .orElseThrow(() -> new IllegalStateException("Stage already claimed"));
        if (claimed.items().isEmpty()) {
            throw new IllegalStateException("Model task has no item");
        }
        ModelTask.Item item = claimed.items().getFirst();
        Instant deadline = boundedDeadline(request.deadline(), claimed.executionDeadline());
        return new TaskCall(claimed, callOf(request, claimed.id(), item.id(), key,
                claimed.executionEpoch(), deadline));
    }

    private static String inputRef(QaCall request) {
        if (request.answerVersionId() != null) {
            return request.answerVersionId().toString();
        }
        if (request.businessRef() == null || request.businessRef().isBlank()) {
            return request.requestKey();
        }
        return request.businessRef();
    }

    private static Instant boundedDeadline(Instant requested, Instant lease) {
        if (lease != null && lease.isBefore(requested)) {
            return lease;
        }
        return requested;
    }

    // Outbound send window is bounded by task deadline and current execution lease.
    private static QaCall callOf(QaCall request, UUID taskId, UUID itemId, UUID callId, long executionEpoch,
            Instant deadline) {
        return new QaCall(taskId, itemId, callId, request.retryOfCallId(), executionEpoch,
                request.answerVersionId(), request.requestId(), request.caller(), request.businessRef(),
                request.stage(), request.provider(), request.model(), request.operation(),
                request.purpose(), request.actor(), request.pricingVersion(), request.rates(),
                request.estimatedTokens(), deadline, request.requestKey(),
                request.inputCount(), request.dimensions());
    }

    private void completeFallback(ModelTask task, long executionEpoch, UUID callId, CallResult result) {
        if (result == null) {
            return;
        }
        if (!result.providerInvoked()) {
            tasks.complete(task.id(), executionEpoch, ModelTask.State.FAILED, null);
            return;
        }
        if (result.succeeded()) {
            tasks.complete(task.id(), executionEpoch, ModelTask.State.SUCCEEDED, callId.toString());
        } else {
            tasks.complete(task.id(), executionEpoch, ModelTask.State.FAILED, callId.toString());
        }
    }

    private static boolean singleItem(ModelTask task) {
        return task.items().size() == 1;
    }

    private record TaskCall(ModelTask task, QaCall call) {}

    @Override
    public int recoverExpired() {
        return outbound.recoverExpired();
    }
}
