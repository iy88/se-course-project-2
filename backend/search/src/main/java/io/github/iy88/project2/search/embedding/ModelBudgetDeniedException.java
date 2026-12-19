package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;

/** Raised before provider dispatch when personal budget or replay rules refuse the attempt. */
public final class ModelBudgetDeniedException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    private final ModelBudgetPort.Decision decision;

    public ModelBudgetDeniedException(ModelBudgetPort.Decision decision) {
        super(decision instanceof ModelBudgetPort.Denied denied ? denied.reason().name() : "ALREADY_AUTHORIZED");
        this.decision = decision;
    }

    public ModelBudgetPort.Decision decision() {
        return decision;
    }
}
