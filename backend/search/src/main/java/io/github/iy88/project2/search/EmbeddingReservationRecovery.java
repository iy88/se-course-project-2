package io.github.iy88.project2.search;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;

final class EmbeddingReservationRecovery {
    private static final Logger LOG = LoggerFactory.getLogger(EmbeddingReservationRecovery.class);
    private final ModelCallRepository calls;
    private final ModelBudgetPort budget;

    EmbeddingReservationRecovery(ModelCallRepository calls, ModelBudgetPort budget) {
        this.calls = calls;
        this.budget = Objects.requireNonNull(budget);
    }

    @EventListener
    public void recoveryRequested(RecoveryRequested event) {
        try {
            recover();
        } catch (RuntimeException failure) {
            LOG.warn("Embedding reservation recovery deferred ({})", failure.getClass().getSimpleName());
        }
    }

    void recover() {
        calls.recoverExpiredReservations(budget);
    }
}
