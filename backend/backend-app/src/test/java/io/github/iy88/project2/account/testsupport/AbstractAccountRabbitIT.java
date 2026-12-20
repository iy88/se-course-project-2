package io.github.iy88.project2.account.testsupport;

import com.rabbitmq.client.AMQP;
import com.rabbitmq.client.Command;
import com.rabbitmq.client.TrafficListener;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxPublisher;
import io.github.iy88.project2.core.async.outbox.OutboxRoute;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;

/** Shared probe for real account queue regressions on the isolated loopback test broker. */
public abstract class AbstractAccountRabbitIT {
    protected static final Duration AWAIT_TIMEOUT = Duration.ofSeconds(30);

    protected static AckProbeConnectionFactory rabbitClient() {
        String value = System.getProperty("it.testRabbitPort");
        if (value == null || !value.matches("[0-9]+")) {
            throw new IllegalStateException("it.testRabbitPort is required");
        }
        int port = Integer.parseInt(value);
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("it.testRabbitPort must be a valid TCP port");
        }
        return new AckProbeConnectionFactory(port);
    }

    protected static CachingConnectionFactory publisherConnection(com.rabbitmq.client.ConnectionFactory client) {
        var connection = new CachingConnectionFactory(client);
        connection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        connection.setPublisherReturns(true);
        return connection;
    }

    protected static void declareTopology(com.rabbitmq.client.ConnectionFactory client, String exchange,
            String queue, String routingKey) throws IOException, TimeoutException {
        try (var connection = client.newConnection(); var channel = connection.createChannel()) {
            channel.exchangeDeclare(exchange, "direct", true);
            // Declare the provisioned topology idempotently; never purge or delete existing queues.
            channel.queueDeclare(queue, true, false, false,
                    Map.of("x-queue-type", "quorum", "x-quorum-initial-group-size", 1));
            channel.queueBind(queue, exchange, routingKey);
        }
    }

    protected static void publishOne(OutboxPublisher publisher, UUID epoch, OutboxRoute route, Instant now)
            throws InterruptedException {
        var result = publisher.publishDue(epoch, route, 10, now);
        if (result.published() != 1) {
            throw new IllegalStateException("Expected one published account task but got " + result);
        }
    }

    protected static MessageEnvelope outboxEnvelope(JdbcTemplate jdbc, UUID sourceId, int dispatchNo) {
        return jdbc.queryForObject("""
                SELECT message_id, recovery_epoch, kind, schema_version, producer, source_type, source_id,
                       source_version, event_or_task_id, destination, routing_key, dispatch_no, payload_ref,
                       correlation_id, causation_id
                FROM public.async_outbox
                WHERE source_id = ? AND dispatch_no = ?
                """, (row, index) -> new MessageEnvelope(row.getObject("message_id", UUID.class),
                row.getObject("recovery_epoch", UUID.class), MessageKind.valueOf(row.getString("kind")),
                row.getString("schema_version"), row.getString("producer"), row.getString("source_type"),
                row.getObject("source_id", UUID.class), row.getLong("source_version"),
                row.getObject("event_or_task_id", UUID.class), row.getString("destination"),
                row.getString("routing_key"), row.getInt("dispatch_no"), row.getString("payload_ref"),
                row.getObject("correlation_id", UUID.class), row.getObject("causation_id", UUID.class)),
                sourceId, dispatchNo);
    }

    protected static String outboxState(JdbcTemplate jdbc, UUID sourceId, int dispatchNo) {
        return jdbc.queryForObject("""
                SELECT publish_state FROM public.async_outbox
                WHERE source_id = ? AND dispatch_no = ?
                """, String.class, sourceId, dispatchNo);
    }

    protected static void await(String description, BooleanSupplier condition) {
        long deadline = System.nanoTime() + AWAIT_TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Waiting for " + description + " was interrupted", interrupted);
            }
        }
        throw new IllegalStateException("Timed out waiting for " + description);
    }

    public static final class AckProbeConnectionFactory extends com.rabbitmq.client.ConnectionFactory {
        private final Map<String, AtomicInteger> acknowledgements = new ConcurrentHashMap<>();
        private final AtomicReference<String> inFlightMessageId = new AtomicReference<>();

        private AckProbeConnectionFactory(int port) {
            setHost("127.0.0.1");
            setPort(port);
            setVirtualHost("/");
            setUsername("guest");
            setPassword("guest");
            setAutomaticRecoveryEnabled(false);
            setConnectionTimeout(3000);
            setTrafficListener(new TrafficListener() {
                @Override
                public void read(Command command) {
                    if (command.getMethod() instanceof AMQP.Basic.Deliver
                            && command.getContentHeader() instanceof AMQP.BasicProperties properties
                            && properties.getMessageId() != null) {
                        inFlightMessageId.set(properties.getMessageId());
                    }
                }

                @Override
                public void write(Command command) {
                    if (command.getMethod() instanceof AMQP.Basic.Ack) {
                        String messageId = inFlightMessageId.getAndSet(null);
                        if (messageId != null) {
                            acknowledgements.computeIfAbsent(messageId, key -> new AtomicInteger())
                                    .incrementAndGet();
                        }
                    }
                }
            });
        }

        public int acknowledgements(UUID messageId) {
            AtomicInteger count = acknowledgements.get(messageId.toString());
            return count == null ? 0 : count.get();
        }
    }
}
