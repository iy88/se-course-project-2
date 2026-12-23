package io.github.iy88.project2.stream;

import io.github.iy88.project2.qa.stream.StreamWakeHub;
import io.github.iy88.project2.qa.stream.StreamWakePublisher;
import io.lettuce.core.api.StatefulRedisConnection;

import java.util.Objects;
import java.util.UUID;

/** Publishes a content-free wake hint to the shared channel and signals local subscribers. */
public final class RedisStreamWakePublisher implements StreamWakePublisher {
    private final StatefulRedisConnection<String, String> connection;
    private final String channel;
    private final StreamWakeHub hub;

    public RedisStreamWakePublisher(StatefulRedisConnection<String, String> connection, String namespace,
            StreamWakeHub hub) {
        this.connection = Objects.requireNonNull(connection, "connection is required");
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("namespace is required");
        }
        this.channel = namespace + ":qa:stream:wake:v1";
        this.hub = Objects.requireNonNull(hub, "hub is required");
    }

    public String channel() {
        return channel;
    }

    @Override
    public void publish(UUID sessionId, long throughSeq) {
        hub.signal(sessionId, throughSeq);
        try {
            var commands = connection.sync();
            if (commands != null) {
                commands.publish(channel, sessionId + ":" + throughSeq);
            }
        } catch (RuntimeException ignored) {
            // Wake delivery is best effort; PG catch-up remains authoritative.
        }
    }
}
