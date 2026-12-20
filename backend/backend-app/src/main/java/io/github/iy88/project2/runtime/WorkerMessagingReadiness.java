package io.github.iy88.project2.runtime;

import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Verifies that every required worker queue, plus any additional queue a subscription source
 * reports such as the sharded question-activity queues, has an active broker subscription.
 */
@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
final class WorkerMessagingReadiness implements RoleReadiness {
    static final Set<String> REQUIRED_QUEUES = Set.of(
            "project2.task.account.email-verification",
            "project2.task.account.avatar-cleanup",
            "project2.event.identity.changed.course.0",
            "project2.event.identity.changed.feedback.0",
            "project2.task.course.search",
            "project2.task.qa.index.write",
            "project2.task.qa.index.cleanup",
            "project2.task.material.extract",
            "project2.task.material.cleanup",
            "project2.task.notification.inbox",
            "project2.task.runtime.recover",
            "project2.task.statistics.material-open");

    private final List<QueueSubscriptionSource> sources;

    WorkerMessagingReadiness(List<QueueSubscriptionSource> sources) {
        this.sources = List.copyOf(sources);
    }

    @Override
    public boolean ready() {
        Map<String, Boolean> observed = new HashMap<>();
        for (QueueSubscriptionSource source : sources) {
            Map<String, Boolean> snapshot;
            try {
                snapshot = source.queueSubscriptions();
            } catch (RuntimeException failure) {
                return false;
            }
            if (snapshot == null) {
                return false;
            }
            for (Map.Entry<String, Boolean> entry : snapshot.entrySet()) {
                observed.merge(entry.getKey(), Boolean.TRUE.equals(entry.getValue()), Boolean::logicalAnd);
            }
        }
        return REQUIRED_QUEUES.stream().allMatch(queue -> Boolean.TRUE.equals(observed.get(queue)))
                && observed.values().stream().allMatch(Boolean.TRUE::equals);
    }
}
