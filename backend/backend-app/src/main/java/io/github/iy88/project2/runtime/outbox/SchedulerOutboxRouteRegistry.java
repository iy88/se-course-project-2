package io.github.iy88.project2.runtime.outbox;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Immutable scheduler route table; every destination and routing key pair is registered once. */
public final class SchedulerOutboxRouteRegistry {
    public static final OutboxRoute ACCOUNT_EMAIL_VERIFICATION =
            new OutboxRoute("project2.task", "account.email-verification");
    public static final OutboxRoute ACCOUNT_AVATAR_CLEANUP =
            new OutboxRoute("project2.task", "account.avatar-cleanup");
    public static final OutboxRoute IDENTITY_CHANGED_COURSE =
            new OutboxRoute("identity.changed.course", "identity.changed.course.0");
    public static final OutboxRoute IDENTITY_CHANGED_FEEDBACK =
            new OutboxRoute("identity.changed.feedback", "identity.changed.feedback.0");
    public static final OutboxRoute COURSE_SEARCH =
            new OutboxRoute("project2.task", "course.search");
    public static final OutboxRoute QA_INDEX_WRITE =
            new OutboxRoute("project2.task", "qa.index.write");
    public static final OutboxRoute QA_INDEX_CLEANUP =
            new OutboxRoute("project2.task", "qa.index.cleanup");
    public static final OutboxRoute MATERIAL_EXTRACT =
            new OutboxRoute("project2.task", "material.extract");
    public static final OutboxRoute MATERIAL_CLEANUP =
            new OutboxRoute("project2.task", "material.cleanup");
    public static final OutboxRoute NOTIFICATION_INBOX =
            new OutboxRoute("project2.task", "notification.inbox");
    public static final OutboxRoute RUNTIME_RECOVER =
            new OutboxRoute("project2.task", "runtime.recover");
    public static final OutboxRoute STATISTICS_MATERIAL_OPEN =
            new OutboxRoute("project2.task", "statistics.material-open");

    public static final List<OutboxRoute> BASELINE_ROUTES = List.of(
            ACCOUNT_EMAIL_VERIFICATION,
            ACCOUNT_AVATAR_CLEANUP,
            IDENTITY_CHANGED_COURSE,
            IDENTITY_CHANGED_FEEDBACK,
            COURSE_SEARCH,
            QA_INDEX_WRITE,
            QA_INDEX_CLEANUP,
            MATERIAL_EXTRACT,
            MATERIAL_CLEANUP,
            NOTIFICATION_INBOX,
            RUNTIME_RECOVER,
            STATISTICS_MATERIAL_OPEN);

    private final List<OutboxRoute> routes;

    public SchedulerOutboxRouteRegistry(Collection<OutboxRoute> routes) {
        Objects.requireNonNull(routes, "routes");
        Set<OutboxRoute> seen = new LinkedHashSet<>();
        List<OutboxRoute> registered = new ArrayList<>();
        for (OutboxRoute route : routes) {
            if (route == null) {
                throw new IllegalArgumentException("Outbox route must not be null");
            }
            if (!seen.add(route)) {
                throw new IllegalStateException("Conflicting outbox route registration: destination="
                        + route.destination() + ", routingKey=" + route.routingKey());
            }
            registered.add(route);
        }
        if (registered.isEmpty()) {
            throw new IllegalArgumentException("At least one outbox route is required");
        }
        this.routes = List.copyOf(registered);
    }

    public static SchedulerOutboxRouteRegistry baseline() {
        return new SchedulerOutboxRouteRegistry(BASELINE_ROUTES);
    }

    public static SchedulerOutboxRouteRegistry withAdditionalRoutes(Collection<OutboxRoute> additional) {
        Objects.requireNonNull(additional, "additional");
        List<OutboxRoute> combined = new ArrayList<>(BASELINE_ROUTES);
        combined.addAll(additional);
        return new SchedulerOutboxRouteRegistry(combined);
    }

    public static SchedulerOutboxRouteRegistry withContributors(
            Collection<SchedulerOutboxRouteContributor> contributors) {
        Objects.requireNonNull(contributors, "contributors");
        List<OutboxRoute> additional = new ArrayList<>();
        for (SchedulerOutboxRouteContributor contributor : contributors) {
            if (contributor == null) {
                throw new IllegalArgumentException("Outbox route contributor must not be null");
            }
            Collection<OutboxRoute> contribution = contributor.routes();
            if (contribution == null) {
                throw new IllegalArgumentException("Outbox route contribution must not be null");
            }
            additional.addAll(contribution);
        }
        return withAdditionalRoutes(additional);
    }

    public List<OutboxRoute> routes() {
        return routes;
    }
}
