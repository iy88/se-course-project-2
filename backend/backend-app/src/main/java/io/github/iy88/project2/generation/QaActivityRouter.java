package io.github.iy88.project2.generation;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import java.util.Objects;
import java.util.UUID;

/** Routes question activity events to the statistics subscriber using the fixed shard route. */
public final class QaActivityRouter implements QaPorts.ActivityRouter {
    private final QaGenerationTopology topology;

    public QaActivityRouter(QaGenerationTopology topology) {
        this.topology = Objects.requireNonNull(topology);
    }

    @Override
    public String destination() {
        return QaGenerationTopology.EVENT_EXCHANGE;
    }

    @Override
    public String routingKey(UUID eventId) {
        return topology.eventRoutingKey(QaGenerationTopology.QUESTION_ACCEPTED_STATISTICS, eventId);
    }
}
