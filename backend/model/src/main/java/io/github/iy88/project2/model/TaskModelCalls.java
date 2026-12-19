package io.github.iy88.project2.model;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

/** Bind each QA stage to a durable task and one stable outbound identity across delivery replays. */
public record TaskModelCalls(ModelTaskService tasks, QaModelCalls outbound) implements QaModelCalls {
    @Override
    public CallResult call(QaCall request, ProviderCallback callback) {
        UUID key = UUID.nameUUIDFromBytes(request.requestKey().getBytes(StandardCharsets.UTF_8));
        var task = tasks.submit(new ModelTaskService.NewTask(request.caller(), key, request.businessRef(),
                request.operation(), request.stage(), request.provider(), request.model(), request.deadline(),
                request.requestKey(), List.of(new ModelTaskService.NewItem(request.answerVersionId().toString()))));
        var claimed = tasks.claim(task.id()).orElseThrow(() -> new IllegalStateException("Stage already claimed"));
        var call = new QaCall(task.id(), claimed.items().getFirst().id(), key, request.retryOfCallId(),
                claimed.executionEpoch(), request.answerVersionId(), request.requestId(), request.caller(),
                request.businessRef(), request.stage(), request.provider(), request.model(), request.operation(),
                request.purpose(), request.actor(), request.pricingVersion(), request.rates(), request.estimatedTokens(),
                claimed.executionDeadline(), request.requestKey(), request.inputCount(), request.dimensions());
        CallResult result = outbound.call(call, callback);
        if (!result.providerInvoked()) {
            tasks.complete(task.id(), claimed.executionEpoch(), ModelTask.State.FAILED, null);
        }
        return result;
    }

    @Override
    public int recoverExpired() {
        return outbound.recoverExpired();
    }
}
