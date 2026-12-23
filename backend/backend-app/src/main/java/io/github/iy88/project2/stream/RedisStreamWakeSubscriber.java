package io.github.iy88.project2.stream;

import io.github.iy88.project2.qa.stream.StreamWakeHub;
import io.lettuce.core.RedisClient;
import io.lettuce.core.pubsub.RedisPubSubAdapter;
import io.lettuce.core.pubsub.StatefulRedisPubSubConnection;

import java.util.Objects;

/** Lazily subscribes to the Redis wake channel so app startup does not require Redis Pub/Sub. */
public final class RedisStreamWakeSubscriber implements AutoCloseable {
    private final RedisClient client;
    private final String channel;
    private final StreamWakeHub hub;
    private StatefulRedisPubSubConnection<String, String> connection;
    private boolean started;
    private boolean closed;

    public RedisStreamWakeSubscriber(RedisClient client, String namespace, StreamWakeHub hub) {
        this.client = Objects.requireNonNull(client, "client is required");
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("namespace is required");
        }
        this.channel = namespace + ":qa:stream:wake:v1";
        this.hub = Objects.requireNonNull(hub, "hub is required");
    }

    public synchronized void ensureStarted() {
        if (started || closed) {
            return;
        }
        StatefulRedisPubSubConnection<String, String> candidate = null;
        try {
            candidate = client.connectPubSub();
            candidate.addListener(new RedisPubSubAdapter<>() {
                @Override
                public void message(String subscribedChannel, String message) {
                    if (!channel.equals(subscribedChannel)) {
                        return;
                    }
                    parseAndSignal(message);
                }
            });
            candidate.sync().subscribe(channel);
            connection = candidate;
            started = true;
        } catch (RuntimeException failure) {
            if (candidate != null) {
                try {
                    candidate.close();
                } catch (RuntimeException ignored) {
                    // Retry lazily on the next subscription.
                }
            }
        }
    }

    private void parseAndSignal(String message) {
        if (message == null) {
            return;
        }
        int separator = message.indexOf(':');
        if (separator <= 0 || separator == message.length() - 1) {
            return;
        }
        try {
            var sessionId = java.util.UUID.fromString(message.substring(0, separator));
            long throughSeq = Long.parseLong(message.substring(separator + 1));
            hub.signal(sessionId, throughSeq);
        } catch (IllegalArgumentException ignored) {
            // Malformed hints are ignored; PG catch-up still converges.
        }
    }

    @Override
    public synchronized void close() {
        closed = true;
        if (connection == null) {
            return;
        }
        try {
            connection.sync().unsubscribe(channel);
        } catch (RuntimeException ignored) {
            // Closing the connection below is sufficient.
        }
        try {
            connection.close();
        } catch (RuntimeException ignored) {
            // Already closed.
        }
        connection = null;
        started = false;
    }
}
