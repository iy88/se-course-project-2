package io.github.iy88.project2.statistics.messaging;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.statistics.QuestionActivityPort;
import io.github.iy88.project2.statistics.QuestionActivityProjector;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** Consumes QA event references; the receipt and student projection share the same commit. */
@Component
final class QuestionActivityMessaging {
    private static final Logger LOG = LoggerFactory.getLogger(QuestionActivityMessaging.class);
    private static final String EXCHANGE = "project2.event";
    private static final String ROUTE = "qa.question-accepted.statistics";
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final List<SimpleMessageListenerContainer> containers = new ArrayList<>();
    private final IdempotentConsumer consumer;
    private final ObjectProvider<QuestionActivityPort> facts;
    private final QuestionActivityProjector projector;
    private final Clock clock;
    private final Environment environment;
    private CachingConnectionFactory connection;

    QuestionActivityMessaging(RuntimeStateStore runtime, ConsumerReceiptStore receipts, TransactionRunner transactions,
            ObjectProvider<QuestionActivityPort> facts, QuestionActivityProjector projector, Clock clock,
            Environment environment) {
        this.consumer = new IdempotentConsumer(runtime, receipts, transactions);
        this.facts = facts;
        this.projector = projector;
        this.clock = clock;
        this.environment = environment;
    }

    @EventListener(ApplicationReadyEvent.class)
    synchronized void start() {
        if (connection != null) {
            return;
        }
        // A deployment without QA has no question queues provisioned yet.
        if (facts.getIfAvailable() == null && !environment.containsProperty("QA_MQ_SHARD_COUNT")) {
            return;
        }
        int shards = environment.getRequiredProperty("QA_MQ_SHARD_COUNT", Integer.class);
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(environment.getRequiredProperty("RABBITMQ_HOST"));
        client.setPort(environment.getRequiredProperty("RABBITMQ_PORT", Integer.class));
        client.setVirtualHost(environment.getRequiredProperty("RABBITMQ_VHOST"));
        client.setUsername(environment.getRequiredProperty("RABBITMQ_CONSUMER_USERNAME"));
        client.setPassword(environment.getRequiredProperty("RABBITMQ_CONSUMER_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        connection = new CachingConnectionFactory(client);
        subscribe(new RabbitPushConsumer(connection), shards);
    }

    void subscribe(RabbitPushConsumer push, int shards) {
        if (shards < 1 || shards > 256) {
            throw new IllegalArgumentException("QA_MQ_SHARD_COUNT must be between 1 and 256");
        }
        for (int index = 0; index < shards; index++) {
            String route = ROUTE + "." + index;
            containers.add(push.start(EXCHANGE + "." + route, 1, 1, message -> process(message, route)));
        }
    }

    DeliveryDisposition process(ReceivedMessage message, String route) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(message.body());
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        if (envelope == null || !message.messageId().equals(envelope.messageId()) || !matches(envelope, route)) {
            return DeliveryDisposition.STALE;
        }
        try {
            return consumer.consumeOnce(envelope, ROUTE, "student-questions", clock.instant(), () -> project(envelope));
        } catch (RuntimeException failure) {
            LOG.warn("Question activity {} will retry ({})", envelope.eventOrTaskId(), failure.getClass().getSimpleName());
            return DeliveryDisposition.DEFERRED;
        }
    }

    private static boolean matches(MessageEnvelope envelope, String route) {
        return envelope.kind() == MessageKind.EVENT && "1".equals(envelope.schemaVersion())
                && "qa".equals(envelope.producer()) && "qa.question-activity".equals(envelope.sourceType())
                && envelope.sourceVersion() == 1 && EXCHANGE.equals(envelope.destination())
                && route.equals(envelope.routingKey()) && envelope.eventOrTaskId().toString().equals(envelope.payloadRef());
    }

    private void project(MessageEnvelope envelope) {
        var fact = facts.getObject().read(envelope.eventOrTaskId());
        if (fact == null || !envelope.eventOrTaskId().equals(fact.eventId())
                || !envelope.sourceId().equals(fact.sessionId())) {
            throw new IllegalStateException("Question activity did not match the published reference");
        }
        projector.consume(fact);
    }

    @PreDestroy
    synchronized void close() {
        for (var container : containers) {
            container.stop();
            container.destroy();
        }
        containers.clear();
        if (connection != null) {
            connection.destroy();
            connection = null;
        }
    }
}
