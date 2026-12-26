package io.github.iy88.project2.qa.bridge;

import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaTitleTasks;
import io.github.iy88.project2.qa.call.QaLlmTrace;
import io.github.iy88.project2.qa.generation.GenerationWorkFailure;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** MQ delivery is acknowledged only after the result or retry intent commits. */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
public final class QaTitleWorker {
    private static final Logger LOG = LoggerFactory.getLogger(QaTitleWorker.class);
    private final QaModelCallGateway gateway;
    private final QaTitleTasks tasks;
    private final QaLlmTrace trace;

    public QaTitleWorker(QaModelCallGateway gateway, QaTitleTasks tasks, QaLlmTrace trace) {
        this.gateway = gateway;
        this.tasks = tasks;
        this.trace = trace;
    }

    public DeliveryDisposition process(UUID taskId, int dispatchNo, UUID recoveryEpoch) {
        var claimed = tasks.claim(taskId, dispatchNo, recoveryEpoch);
        if (claimed.isEmpty()) {
            return DeliveryDisposition.DUPLICATE;
        }
        var claim = claimed.get();
        String title;
        try {
            title = gateway.title(claim.input(), claim.callId(), () -> tasks.beforeSend(claim));
        } catch (RuntimeException failure) {
            GenerationWorkFailure work = failure instanceof GenerationWorkFailure known ? known : null;
            tasks.fail(claim, work != null && work.retryable(), work == null ? null : work.retryAfter());
            LOG.warn("Title generation failed ({})", failure.getClass().getSimpleName());
            return DeliveryDisposition.PROCESSED;
        }
        tasks.finish(claim, title);
        return DeliveryDisposition.PROCESSED;
    }

    public int recover(int limit, UUID recoveryEpoch) {
        int count = 0;
        for (var due : tasks.due(limit)) {
            if (tasks.recover(due, due.sending() ? completedOutput(due.callId()) : null, recoveryEpoch)) {
                count++;
            }
        }
        return count;
    }

    private String completedOutput(UUID callId) {
        return trace.readCall(callId)
                .filter(call -> "TITLE".equals(call.stage()) && call.status() == QaPorts.CallStatus.SUCCEEDED
                        && call.outputStatus() == QaPorts.OutputStatus.COMPLETE)
                .flatMap(call -> trace.readOutputMessage(callId))
                .map(QaPorts.LlmMessage::content).orElse(null);
    }
}
