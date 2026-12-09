package io.github.iy88.project2.core.async.outbox;

/**
 * Identifies one registered AMQP route so a publisher can filter due intents before the batch
 * limit is applied.
 */
public record OutboxRoute(String destination, String routingKey) {

    public OutboxRoute {
        requireText(destination, "destination");
        requireText(routingKey, "routingKey");
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
