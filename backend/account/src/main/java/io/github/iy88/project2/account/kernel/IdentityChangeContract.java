package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Shared identifiers and normalized envelope helpers for the durable identity handoff. */
public final class IdentityChangeContract {
    public static final String PRODUCER = "account";
    public static final String SOURCE_TYPE = "identity_change";
    public static final String SCHEMA_VERSION = "1";
    public static final int INITIAL_DISPATCH = 1;
    public static final int SHARDS = 1;
    public static final String CONSUMER_COURSE = "COURSE";
    public static final String CONSUMER_FEEDBACK = "FEEDBACK";
    public static final String ROOT_SCOPE = "root";
    public static final String COURSE_DESTINATION = "identity.changed.course";
    public static final String FEEDBACK_DESTINATION = "identity.changed.feedback";
    public static final String COURSE_ROUTING_KEY = "identity.changed.course.0";
    public static final String FEEDBACK_ROUTING_KEY = "identity.changed.feedback.0";
    public static final String COURSE_QUEUE = "project2.event.identity.changed.course.0";
    public static final String FEEDBACK_QUEUE = "project2.event.identity.changed.feedback.0";
    public static final OutboxRoute COURSE_ROUTE = new OutboxRoute(COURSE_DESTINATION, COURSE_ROUTING_KEY);
    public static final OutboxRoute FEEDBACK_ROUTE = new OutboxRoute(FEEDBACK_DESTINATION, FEEDBACK_ROUTING_KEY);
    public static final List<OutboxRoute> ROUTES = List.of(COURSE_ROUTE, FEEDBACK_ROUTE);
    public static final List<Consumer> CONSUMERS = List.of(Consumer.COURSE, Consumer.FEEDBACK);

    public static final Set<String> CHANGE_TYPES = Set.of(
            "ACCOUNT_DISABLED", "ACCOUNT_ENABLED", "QUALIFICATION_APPROVED", "QUALIFICATION_REJECTED");

    private IdentityChangeContract() { }

    public enum Consumer {
        COURSE(CONSUMER_COURSE, COURSE_DESTINATION, COURSE_ROUTING_KEY, COURSE_QUEUE),
        FEEDBACK(CONSUMER_FEEDBACK, FEEDBACK_DESTINATION, FEEDBACK_ROUTING_KEY, FEEDBACK_QUEUE);

        private final String code;
        private final String destination;
        private final String routingKey;
        private final String queue;

        Consumer(String code, String destination, String routingKey, String queue) {
            this.code = code;
            this.destination = destination;
            this.routingKey = routingKey;
            this.queue = queue;
        }

        public String code() {
            return code;
        }

        public String destination() {
            return destination;
        }

        public String routingKey() {
            return routingKey;
        }

        public String queue() {
            return queue;
        }

        public String receiptConsumer() {
            return destination;
        }

        public OutboxRoute route() {
            return new OutboxRoute(destination, routingKey);
        }

        public static Consumer require(String value) {
            for (Consumer candidate : values()) {
                if (candidate.code.equals(value) || candidate.destination.equals(value)) {
                    return candidate;
                }
            }
            throw new IllegalArgumentException("Unknown identity change consumer");
        }
    }

    public static String payloadRef(UUID changeId) {
        return changeId.toString();
    }

    public static String dedupeDigest(UUID changeId, UUID accountId, String changeType, String reason,
            java.time.Instant occurredAt, Consumer consumer) {
        String normalized = destination(consumer) + "\n" + changeId + "\n" + accountId + "\n" + changeType
                + "\n" + reason + "\n" + occurredAt;
        try {
            byte[] bytes = MessageDigest.getInstance("SHA-256")
                    .digest(normalized.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }

    public static String destination(Consumer consumer) {
        return consumer.destination();
    }
}
