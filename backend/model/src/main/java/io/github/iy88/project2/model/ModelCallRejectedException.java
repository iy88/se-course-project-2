package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;

/** Internal rejection from the atomic attempt authorization transaction. */
public final class ModelCallRejectedException extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    public enum Code { BUDGET_DENIED, ALREADY_AUTHORIZED, DUPLICATE_CALL, STALE_EXECUTION }

    private final Code code;
    private final transient ModelBudgetPort.Decision decision;

    public ModelCallRejectedException(Code code, ModelBudgetPort.Decision decision) {
        super(code.name());
        this.code = code;
        this.decision = decision;
    }

    public Code code() {
        return code;
    }

    public ModelBudgetPort.Decision decision() {
        return decision;
    }
}
