package io.github.iy88.project2.generation;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaActivityRouterTest {
    @Test
    void routesActivityEventWithFixedShard() {
        UUID eventId = UUID.randomUUID();
        QaGenerationTopology topology = new QaGenerationTopology(4);
        QaActivityRouter router = new QaActivityRouter(topology);

        assertThat(router.destination()).isEqualTo("project2.event");
        assertThat(router.routingKey(eventId)).isEqualTo(
                "qa.question-accepted.statistics." + topology.shard(eventId));
    }
}
