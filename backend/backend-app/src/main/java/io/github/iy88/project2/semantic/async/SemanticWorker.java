package io.github.iy88.project2.semantic.async;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer.DeliveryControl;
import io.github.iy88.project2.semantic.async.SemanticTasks.Attempt;
import io.github.iy88.project2.semantic.async.SemanticTasks.Settlement;

import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class SemanticWorker {
    private static final Logger LOG = LoggerFactory.getLogger(SemanticWorker.class);
    private final SemanticTasks tasks;
    private final SemanticPageCalculator calculator;
    private final TransactionRunner transactions;
    private final Clock clock;

    SemanticWorker(SemanticTasks tasks, SemanticPageCalculator calculator, TransactionRunner transactions, Clock clock) {
        this.tasks = tasks;
        this.calculator = calculator;
        this.transactions = transactions;
        this.clock = clock;
    }

    Settlement execute(MessageEnvelope envelope, boolean redelivered, DeliveryControl control,
            ScheduledExecutorService watchdog) {
        try {
            var claim = transactions.inTransaction(() -> tasks.claim(envelope, redelivered));
            if (claim.attempt() == null) {
                return claim.settlement();
            }
            return runAttempt(claim.attempt(), control, watchdog);
        } catch (SemanticTasks.AttemptExpired expired) {
            return Settlement.CLOSE;
        } catch (RuntimeException uncertain) {
            LOG.warn("Semantic task settlement will be recovered ({})", uncertain.getClass().getSimpleName());
            return Settlement.CLOSE;
        }
    }

    private Settlement runAttempt(Attempt attempt, DeliveryControl control, ScheduledExecutorService watchdog) {
        long remaining = Duration.between(clock.instant(), attempt.deadline()).toNanos();
        var expiry = watchdog.schedule(control::closeChannel, Math.max(0, remaining), TimeUnit.NANOSECONDS);
        try {
            return compute(attempt, control);
        } finally {
            expiry.cancel(false);
        }
    }

    private Settlement compute(Attempt attempt, DeliveryControl control) {
        if (!control.isOpen()) {
            return Settlement.CLOSE;
        }
        PreparedPage prepared;
        try {
            prepared = calculator.prepare(attempt.type(), attempt.scopeKey(), attempt.generation(),
                    attempt.corpusRevision(), attempt.batchId(), attempt.checkpoint());
        } catch (RuntimeException failure) {
            return retry(attempt, control);
        }
        try {
            return control.isOpen() ? transactions.inTransaction(() -> tasks.commit(attempt, prepared))
                    : Settlement.CLOSE;
        } catch (SemanticTasks.PageWriteFailure failure) {
            return retry(attempt, control);
        }
    }

    private Settlement retry(Attempt attempt, DeliveryControl control) {
        return control.isOpen() ? transactions.inTransaction(() -> tasks.retry(attempt)) : Settlement.CLOSE;
    }
}
