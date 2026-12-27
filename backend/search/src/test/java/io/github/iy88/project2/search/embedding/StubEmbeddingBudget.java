package io.github.iy88.project2.search.embedding;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import java.util.UUID;

/** For transport tests that isolate dispatch from the account ledger. */
public enum StubEmbeddingBudget implements ModelBudgetPort {
    INSTANCE;

    @Override
    public Decision authorize(AuthorizationRequest request) {
        UUID accountId = request.actor().type() == ActorType.ACCOUNT ? request.actor().accountId() : null;
        return new Authorized(new Authorization(request.attemptId(), BudgetMode.SYSTEM_EXEMPT, true, accountId,
                "synthetic-v1", null, 0L, 0L, 0L, null, null, null, null, request.sendBefore()));
    }

    @Override
    public UsageRecord settle(Settlement settlement) {
        return null;
    }

    @Override
    public void release(UUID attemptId, ReleaseBasis basis) {
        // This fixture has no reservations.
    }
}
