package io.github.iy88.project2.search;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import io.github.iy88.project2.search.embedding.ModelCallRepository;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;

final class EmbeddingReservationRecovery {
    private final ModelCallRepository calls;
    private final ObjectProvider<ModelBudgetPort> budgets;

    EmbeddingReservationRecovery(ModelCallRepository calls, ObjectProvider<ModelBudgetPort> budgets) {
        this.calls = calls;
        this.budgets = budgets;
    }

    @Scheduled(fixedDelay = 10_000L)
    void recover() {
        budgets.ifAvailable(calls::recoverExpiredReservations);
    }
}
