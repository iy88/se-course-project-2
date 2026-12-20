package io.github.iy88.project2.runtime;

import static org.assertj.core.api.Assertions.assertThat;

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
        var readiness = new WorkerMessagingReadiness(List.of(() -> queues));
        assertThat(readiness.ready()).isTrue();

        queues.put("project2.task.statistics.material-open", false);
        assertThat(readiness.ready()).isFalse();

        queues.put("project2.task.statistics.material-open", true);
        queues.remove("project2.task.runtime.recover");
        assertThat(readiness.ready()).isFalse();
    }

    @Test
    void keepsUnconsumedQuestionActivityQueueOutOfWorkerRequirements() {
        assertThat(WorkerMessagingReadiness.REQUIRED_QUEUES)
                .doesNotContain("project2.event.qa.question-accepted.statistics.0");
    }

    @Test
    void rejectsMissingConsumersOrSubscriptionSnapshotFailures() {
        var queues = allReadyQueues();
        var sources = new java.util.ArrayList<QueueSubscriptionSource>();
        for (Map.Entry<String, Boolean> entry : queues.entrySet()) {
            sources.add(() -> Map.of(entry.getKey(), entry.getValue()));
        }
        var complete = sources.subList(0, WorkerMessagingReadiness.REQUIRED_QUEUES.size());
        assertThat(new WorkerMessagingReadiness(complete).ready()).isTrue();
        assertThat(new WorkerMessagingReadiness(complete.subList(1, complete.size())).ready()).isFalse();
        assertThat(new WorkerMessagingReadiness(List.of(() -> {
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
}
