package io.github.iy88.project2.qa.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteContributor;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class QaActivityRuntimeConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(QaActivityRuntimeConfiguration.class);

    @Test
    void defaultsToASingleProjectEventShard() {
        runner.withPropertyValues("APP_ROLE=api").run(context -> {
            assertThat(context).hasNotFailed()
                    .hasSingleBean(QaActivityTopology.class)
                    .hasSingleBean(QaPorts.ActivityRouter.class)
                    .hasSingleBean(SchedulerOutboxRouteContributor.class);
            var topology = context.getBean(QaActivityTopology.class);
            assertThat(topology.shardCount()).isEqualTo(1);
            assertThat(topology.destination()).isEqualTo("project2.event");
            assertThat(topology.routes()).hasSize(1);
        });
    }

    @Test
    void readsTheConfiguredShardCount() {
        runner.withPropertyValues("APP_ROLE=scheduler", "QA_MQ_SHARD_COUNT=4").run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(QaActivityTopology.class).routes()).hasSize(4);
        });
    }

    @Test
    void rejectsInvalidShardCounts() {
        runner.withPropertyValues("QA_MQ_SHARD_COUNT=0").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("QA_MQ_SHARD_COUNT=257").run(context -> assertThat(context).hasFailed());
        runner.withPropertyValues("QA_MQ_SHARD_COUNT=invalid").run(context ->
                assertThat(context.getStartupFailure())
                        .hasRootCauseInstanceOf(IllegalArgumentException.class)
                        .hasStackTraceContaining("QA_MQ_SHARD_COUNT"));
    }
}
