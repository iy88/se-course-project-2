package io.github.iy88.project2.search.query;

import io.github.iy88.project2.contracts.course.ModelBudgetPort;
import java.util.function.Supplier;

/**
 * Carries the trusted server-derived budget actor for the current request without putting client
 * input or per-account fields into the shared ranking fingerprint.
 */
public final class SearchActorContext {
    private static final ThreadLocal<ModelBudgetPort.Actor> CURRENT = new ThreadLocal<>();

    private SearchActorContext() { }

    public static <T> T withActor(ModelBudgetPort.Actor actor, Supplier<T> action) {
        ModelBudgetPort.Actor previous = CURRENT.get();
        CURRENT.set(actor);
        try {
            return action.get();
        } finally {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        }
    }

    static ModelBudgetPort.Actor currentOrDefault() {
        ModelBudgetPort.Actor actor = CURRENT.get();
        return actor == null ? ModelBudgetPort.Actor.system() : actor;
    }
}
