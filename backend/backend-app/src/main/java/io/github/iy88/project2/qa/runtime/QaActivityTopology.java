package io.github.iy88.project2.qa.runtime;

import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.runtime.outbox.SchedulerOutboxRouteContributor;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Owns the question-accepted statistics event exchange and shard routes. Shard selection uses
 * the canonical UUID text, SHA-256 first four unsigned bytes, modulo the configured shard count.
 */
public final class QaActivityTopology
        implements QaPorts.ActivityRouter, SchedulerOutboxRouteContributor {
    public static final String EVENT_EXCHANGE = "project2.event";
    public static final String QUESTION_ACCEPTED_STATISTICS = "qa.question-accepted.statistics";
    public static final int DEFAULT_SHARD_COUNT = 1;
    public static final int MAX_SHARD_COUNT = 256;

    private final int shardCount;

    public QaActivityTopology(int shardCount) {
        if (shardCount < DEFAULT_SHARD_COUNT || shardCount > MAX_SHARD_COUNT) {
            throw new IllegalArgumentException("shardCount must be between 1 and 256");
        }
        this.shardCount = shardCount;
    }

    public int shardCount() {
        return shardCount;
    }

    public int shard(UUID eventId) {
        Objects.requireNonNull(eventId, "eventId");
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(eventId.toString().getBytes(StandardCharsets.UTF_8));
            long value = ((long) (digest[0] & 0xff) << 24)
                    | ((long) (digest[1] & 0xff) << 16)
                    | ((long) (digest[2] & 0xff) << 8)
                    | (long) (digest[3] & 0xff);
            return (int) (value % shardCount);
        } catch (NoSuchAlgorithmException missing) {
            throw new IllegalStateException("SHA-256 is unavailable", missing);
        }
    }

    public String eventRoutingKey(UUID eventId) {
        return QUESTION_ACCEPTED_STATISTICS + "." + shard(eventId);
    }

    @Override
    public String destination() {
        return EVENT_EXCHANGE;
    }

    @Override
    public String routingKey(UUID eventId) {
        return eventRoutingKey(eventId);
    }

    @Override
    public List<OutboxRoute> routes() {
        List<OutboxRoute> routes = new ArrayList<>(shardCount);
        for (int shard = 0; shard < shardCount; shard++) {
            routes.add(new OutboxRoute(EVENT_EXCHANGE, QUESTION_ACCEPTED_STATISTICS + "." + shard));
        }
        return List.copyOf(routes);
    }
}
