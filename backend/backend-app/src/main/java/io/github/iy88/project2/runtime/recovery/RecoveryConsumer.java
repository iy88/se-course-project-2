package io.github.iy88.project2.runtime.recovery;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.consumer.IdempotentConsumer;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.RecoveryRequested;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.postgresql.SpringTransactionRunner;
import io.github.iy88.project2.rabbitmq.QueueSubscriptionSource;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.util.Map;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
@ConditionalOnProperty(name = "APP_ROLE", havingValue = "worker")
final class RecoveryConsumer implements QueueSubscriptionSource, AutoCloseable, DisposableBean {
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final IdempotentConsumer consumer;
    private final Clock clock;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate detached;
    private final Environment environment;
    private RabbitPushConsumer pushConsumer;
    private CachingConnectionFactory connection;
    private SimpleMessageListenerContainer container;

    RecoveryConsumer(RuntimeStateStore runtime, ConsumerReceiptStore receipts, PlatformTransactionManager manager,
            Clock clock, ApplicationEventPublisher events, Environment environment) {
        this.consumer = new IdempotentConsumer(runtime, receipts, new SpringTransactionRunner(manager));
        this.clock = clock;
        this.events = events;
        this.environment = environment;
        detached = new TransactionTemplate(manager);
        detached.setPropagationBehavior(TransactionDefinition.PROPAGATION_NOT_SUPPORTED);
    }

    @EventListener(ApplicationReadyEvent.class)
    public synchronized void start() {
        if (container != null) {
            return;
        }
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(environment.getRequiredProperty("RABBITMQ_HOST"));
        client.setPort(environment.getRequiredProperty("RABBITMQ_PORT", Integer.class));
        client.setVirtualHost(environment.getRequiredProperty("RABBITMQ_VHOST"));
        client.setUsername(environment.getRequiredProperty("RABBITMQ_CONSUMER_USERNAME"));
        client.setPassword(environment.getRequiredProperty("RABBITMQ_CONSUMER_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        client.setConnectionTimeout(3000);
        connection = new CachingConnectionFactory(client);
        pushConsumer = new RabbitPushConsumer(connection);
        container = pushConsumer.start("project2.task." + RecoveryTrigger.ROUTE,
                1, 1, this::consume);
    }

    DeliveryDisposition consume(ReceivedMessage message) {
        MessageEnvelope envelope;
        try {
            envelope = codec.decode(message.body());
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        if (envelope == null || !message.messageId().equals(envelope.messageId())
                || !validEnvelope(envelope)) {
            return DeliveryDisposition.STALE;
        }
        var request = new RecoveryRequested(envelope.recoveryEpoch());
        // Handler transactions must commit independently before the receipt can be completed.
        return consumer.consumeOnce(envelope, RecoveryTrigger.ROUTE, "global", clock.instant(),
                () -> detached.executeWithoutResult(tx -> events.publishEvent(request)));
    }

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        return pushConsumer == null ? Map.of() : pushConsumer.queueSubscriptions();
    }

    private static boolean validEnvelope(MessageEnvelope envelope) {
        return RecoveryTrigger.ROUTE.equals(envelope.routingKey()) && envelope.kind() == MessageKind.TASK
                && "project2.task".equals(envelope.destination()) && "1".equals(envelope.schemaVersion())
                && "runtime_recovery".equals(envelope.sourceType()) && "runtime".equals(envelope.producer())
                && envelope.sourceVersion() == 1
                && envelope.sourceId().equals(envelope.eventOrTaskId())
                && envelope.eventOrTaskId().toString().equals(envelope.payloadRef());
    }

    @Override
    public synchronized void close() {
        try {
            if (container != null) {
                container.stop();
                container.destroy();
                container = null;
            }
        } finally {
            if (connection != null) {
                connection.destroy();
                connection = null;
            }
        }
    }

    @Override
    public void destroy() {
        close();
    }
}
