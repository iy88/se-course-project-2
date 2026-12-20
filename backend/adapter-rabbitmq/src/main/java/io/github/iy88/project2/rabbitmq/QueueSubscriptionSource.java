package io.github.iy88.project2.rabbitmq;

import java.util.Map;

/** Readiness view of the queues a consumer role is actively subscribed to. */
public interface QueueSubscriptionSource {

    /** Returns queue name to whether an active broker subscription is present. */
    Map<String, Boolean> queueSubscriptions();
}
