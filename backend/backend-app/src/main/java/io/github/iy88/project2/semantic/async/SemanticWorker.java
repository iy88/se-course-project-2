package io.github.iy88.project2.semantic.async;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.runtime.GuardedWork;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer.DeliveryControl;
import io.github.iy88.project2.semantic.async.SemanticTasks.Attempt;
import io.github.iy88.project2.semantic.async.SemanticTasks.Settlement;

import java.time.Clock;
import java.time.Duration;
import java.util.function.Supplier;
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

    Settlement execute(MessageEnvelope envelope, boolean redelivered, DeliveryControl control) {
        try {
            var claim = ownedTransaction(control, () -> {
                var claimed = tasks.claim(envelope, redelivered);
                if (claimed.attempt() != null) {
                    GuardedWork.claimCurrent(Duration.between(clock.instant(), claimed.attempt().deadline()));
                }
                return claimed;
            });
            if (claim.attempt() == null) {
                return claim.settlement();
            }
            return compute(claim.attempt(), control);
        } catch (GuardedWork.Unavailable lost) {
            throw lost;
        } catch (SemanticTasks.AttemptExpired expired) {
            return Settlement.CLOSE;
        } catch (RuntimeException uncertain) {
            LOG.warn("Semantic task settlement will be recovered ({})", uncertain.getClass().getSimpleName());
            return Settlement.CLOSE;
        }
    }

    private Settlement compute(Attempt attempt, DeliveryControl control) {
        checkDelivery(control);
        PreparedPage prepared;
        try {
            prepared = calculator.prepare(attempt.type(), attempt.scopeKey(), attempt.generation(),
                    attempt.corpusRevision(), attempt.batchId(), attempt.checkpoint(), attempt.pageAttempt());
        } catch (GuardedWork.Unavailable lost) {
            throw lost;
        } catch (RuntimeException failure) {
            return retry(attempt, control);
        }
        try {
            return ownedTransaction(control, () -> tasks.commit(attempt, prepared));
        } catch (SemanticTasks.PageWriteFailure failure) {
            return retry(attempt, control);
        }
    }

    private Settlement retry(Attempt attempt, DeliveryControl control) {
        return ownedTransaction(control, () -> tasks.retry(attempt));
    }

    private <T> T ownedTransaction(DeliveryControl control, Supplier<T> operation) {
        return transactions.inTransaction(() -> {
            checkDelivery(control);
            T result = operation.get();
            checkDelivery(control);
            return result;
        });
    }

    private static void checkDelivery(DeliveryControl control) {
        GuardedWork.checkCurrent();
        if (!control.isOpen()) {
            throw new SemanticTasks.AttemptExpired();
        }
    }
}
