package io.github.iy88.project2.runtime.outbox;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import java.util.Collection;

/**
 * Adds routes to the scheduler's registry without changing this package. A contribution that
 * conflicts with an existing destination and routing key stops application startup.
 */
@FunctionalInterface
public interface SchedulerOutboxRouteContributor {
    Collection<OutboxRoute> routes();
}
