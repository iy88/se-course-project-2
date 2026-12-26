package io.github.iy88.project2.qa.generation;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QaGenerationTopologyTest {
    @Test
    void shardUsesFirstFourUnsignedSha256BytesOfCanonicalUuidText() throws Exception {
        UUID id = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
        byte[] digest = MessageDigest.getInstance("SHA-256")
                .digest(id.toString().getBytes(StandardCharsets.UTF_8));
        long value = ((long) (digest[0] & 0xff) << 24)
                | ((long) (digest[1] & 0xff) << 16)
                | ((long) (digest[2] & 0xff) << 8)
                | (long) (digest[3] & 0xff);
        QaGenerationTopology topology = new QaGenerationTopology(8);

        assertThat(topology.shard(id)).isEqualTo((int) (value % 8));
        assertThat(topology.taskRoutingKey(QaGenerationTopology.QA_GENERATION, id))
                .isEqualTo("qa.generation." + topology.shard(id));
        assertThat(topology.taskQueue(QaGenerationTopology.QA_GENERATION, 3))
                .isEqualTo("project2.task.qa.generation.3");
        assertThat(topology.eventQueue(QaGenerationTopology.QUESTION_ACCEPTED_STATISTICS, 2))
                .isEqualTo("project2.event.qa.question-accepted.statistics.2");
        assertThat(topology.ownedTaskRoutes()).hasSize(7 * 8);
        assertThat(topology.ownedEventRoutes()).hasSize(8);
        assertThat(topology.taskBindings()).hasSize(7 * 8);
        assertThat(topology.eventBindings()).hasSize(8);
        assertThat(QaGenerationTopology.MODEL_TASK_ROUTES).containsExactly(
                QaGenerationTopology.MODEL_QUERY_EMBEDDING,
                QaGenerationTopology.MODEL_RERANK,
                QaGenerationTopology.MODEL_GENERATE);
        assertThat(QaGenerationTopology.TASK_ROUTES).contains(
                QaGenerationTopology.QA_GENERATION,
                QaGenerationTopology.QA_DEADLINE,
                QaGenerationTopology.QA_TITLE,
                QaGenerationTopology.MODEL_COMPLETED_QA);
        assertThat(topology.taskRoutes(QaGenerationTopology.MODEL_COMPLETED_QA))
                .anySatisfy(route -> assertThat(route.routingKey()).isEqualTo("model.completed.qa.7"));
        assertThat(topology.taskBindings())
                .anySatisfy(binding -> {
                    assertThat(binding.queue()).isEqualTo("project2.task.model.generate.3");
                    assertThat(binding.routingKey()).isEqualTo("model.generate.3");
                });
    }
}
