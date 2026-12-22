package io.github.iy88.project2.generation;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteContributor;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** Contributes QA task and activity routes to the single scheduler outbox registry. */
final class QaGenerationOutboxRouteContributor implements SchedulerOutboxRouteContributor {
    private final QaGenerationTopology topology;

    QaGenerationOutboxRouteContributor(QaGenerationTopology topology) {
        this.topology = Objects.requireNonNull(topology);
    }

    @Override
    public Collection<OutboxRoute> routes() {
        List<OutboxRoute> routes = new ArrayList<>(topology.ownedTaskRoutes());
        routes.addAll(topology.ownedEventRoutes());
        return List.copyOf(routes);
    }
}
