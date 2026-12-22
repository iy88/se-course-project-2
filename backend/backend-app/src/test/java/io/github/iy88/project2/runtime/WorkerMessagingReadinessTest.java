package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.iy88.project2.qa.generation.QaGenerationTopology;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

class WorkerMessagingReadinessTest {
    @Test
    void requiresAnActiveSubscriptionForEveryRequiredQueue() {
        var queues = allReadyQueues();
        var readiness = readiness(List.of(() -> queues));
        assertThat(readiness.ready()).isTrue();

        queues.put("project2.task.statistics.material-open", false);
        assertThat(readiness.ready()).isFalse();

        queues.put("project2.task.statistics.material-open", true);
        queues.remove("project2.task.runtime.recover");
        assertThat(readiness.ready()).isFalse();
    }

    @Test
    void rejectsMissingConsumersOrSubscriptionSnapshotFailures() {
        var queues = allReadyQueues();
        var sources = new java.util.ArrayList<QueueSubscriptionSource>();
        for (Map.Entry<String, Boolean> entry : queues.entrySet()) {
            sources.add(() -> Map.of(entry.getKey(), entry.getValue()));
        }
        var complete = sources.subList(0, WorkerMessagingReadiness.REQUIRED_QUEUES.size());
        assertThat(readiness(complete).ready()).isTrue();
        assertThat(readiness(complete.subList(1, complete.size())).ready()).isFalse();
        assertThat(readiness(List.of(() -> {
            throw new IllegalStateException("broker connection closed");
        })).ready()).isFalse();
    }

    private static HashMap<String, Boolean> allReadyQueues() {
        var queues = new HashMap<String, Boolean>();
        WorkerMessagingReadiness.REQUIRED_QUEUES.forEach(queue -> queues.put(queue, true));
        return queues;
    }

    @Test
    void collectsAllWorkerQueueSourcesFromTheWorkerContext() {
        new ApplicationContextRunner()
                .withUserConfiguration(WorkerMessagingReadiness.class)
                .withPropertyValues("APP_ROLE=worker")
                .withBean(QueueSubscriptionSource.class, () -> (QueueSubscriptionSource) WorkerMessagingReadinessTest::allReadyQueues)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(WorkerMessagingReadiness.class).ready()).isTrue();
                });
    }

    @Test
    void isNotReadyWhenTheWorkerContextHasNoSubscriptionSources() {
        new ApplicationContextRunner()
                .withUserConfiguration(WorkerMessagingReadiness.class)
                .withPropertyValues("APP_ROLE=worker")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(WorkerMessagingReadiness.class).ready()).isFalse();
                });
    }

    @Test
    void requiresConfiguredQaTaskQueuesWhenTopologyIsPresent() {
        var topology = new QaGenerationTopology(2);
        var queues = allReadyQueues();
        topology.taskBindings().forEach(binding -> queues.put(binding.queue(), true));
        var runner = new ApplicationContextRunner()
                .withUserConfiguration(WorkerMessagingReadiness.class)
                .withPropertyValues("APP_ROLE=worker")
                .withBean(QaGenerationTopology.class, () -> topology)
                .withBean(QueueSubscriptionSource.class,
                        () -> (QueueSubscriptionSource) () -> queues);

        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(WorkerMessagingReadiness.class).ready()).isTrue();
        });
        queues.put(topology.taskQueue(QaGenerationTopology.MODEL_RERANK, 1), false);
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(WorkerMessagingReadiness.class).ready()).isFalse();
        });
    }

    @Test
    void requiresAdditionalQueuesReportedBySubscriptionSources() {
        var required = allReadyQueues();
        var shardQueues = new HashMap<String, Boolean>();
        shardQueues.put("project2.event.qa.question-accepted.statistics.0", true);
        shardQueues.put("project2.event.qa.question-accepted.statistics.1", true);
        var readiness = readiness(List.of(() -> required, () -> shardQueues));
        assertThat(readiness.ready()).isTrue();

        shardQueues.put("project2.event.qa.question-accepted.statistics.1", false);
        assertThat(readiness.ready()).isFalse();

        shardQueues.put("project2.event.qa.question-accepted.statistics.1", true);
        required.remove("project2.task.qa.index.write");
        assertThat(readiness.ready()).isFalse();
    }

    @Test
    void rejectsConflictingAdditionalQueueSnapshotsAndEmptySnapshots() {
        var required = allReadyQueues();
        var extra = "project2.event.qa.question-accepted.statistics.0";
        var readyShard = Map.of(extra, true);
        var unreadyShard = Map.of(extra, false);
        assertThat(readiness(List.of(() -> required, () -> readyShard, () -> unreadyShard))
                .ready()).isFalse();
        assertThat(readiness(List.of(() -> required, () -> unreadyShard, () -> readyShard))
                .ready()).isFalse();

        assertThat(readiness(List.of(() -> Map.<String, Boolean>of())).ready()).isFalse();
    }

    private static WorkerMessagingReadiness readiness(List<QueueSubscriptionSource> sources) {
        return new WorkerMessagingReadiness(sources, (QaGenerationTopology) null);
    }
}
