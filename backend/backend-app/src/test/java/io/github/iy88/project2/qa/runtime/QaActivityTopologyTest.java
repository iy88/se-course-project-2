package io.github.iy88.project2.qa.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaActivityTopologyTest {
    @Test
    void shardUsesFirstFourUnsignedSha256BytesOfCanonicalUuidText() throws Exception {
        UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(id.toString().getBytes(StandardCharsets.UTF_8));
        long value = ((long) (digest[0] & 0xff) << 24)
                | ((long) (digest[1] & 0xff) << 16)
                | ((long) (digest[2] & 0xff) << 8)
                | (long) (digest[3] & 0xff);
        QaActivityTopology topology = new QaActivityTopology(8);

        assertThat(topology.shard(id)).isEqualTo((int) (value % 8));
        assertThat(topology.destination()).isEqualTo("project2.event");
        assertThat(topology.routingKey(id))
                .isEqualTo("qa.question-accepted.statistics." + topology.shard(id));
        assertThat(topology.eventRoutingKey(id)).isEqualTo(topology.routingKey(id));
    }

    @Test
    void registersEveryConfiguredShardOnTheProjectEventExchange() {
        QaActivityTopology topology = new QaActivityTopology(3);

        assertThat(topology.routes()).containsExactly(
                new OutboxRoute("project2.event", "qa.question-accepted.statistics.0"),
                new OutboxRoute("project2.event", "qa.question-accepted.statistics.1"),
                new OutboxRoute("project2.event", "qa.question-accepted.statistics.2"));
        assertThat(new QaActivityTopology(1).routes()).containsExactly(
                new OutboxRoute("project2.event", "qa.question-accepted.statistics.0"));
    }

    @Test
    void rejectsShardCountsOutsideTheSharedRange() {
        assertThatThrownBy(() -> new QaActivityTopology(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new QaActivityTopology(257))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
