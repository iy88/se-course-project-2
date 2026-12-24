package io.github.iy88.project2.rabbitmq;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.ShutdownSignalException;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.runtime.GuardedWork;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.ChannelProxy;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionListener;
import org.springframework.amqp.rabbit.listener.AsyncConsumerRestartedEvent;
import org.springframework.amqp.rabbit.listener.AsyncConsumerStoppedEvent;
import org.springframework.amqp.rabbit.listener.ConsumeOkEvent;
import org.springframework.amqp.rabbit.listener.ListenerContainerConsumerFailedEvent;
import org.springframework.amqp.rabbit.listener.ListenerContainerConsumerTerminatedEvent;
import org.springframework.amqp.rabbit.listener.MissingQueueEvent;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;

public final class RabbitPushConsumer implements QueueSubscriptionSource {
    private final ConnectionFactory connectionFactory;
    private final Map<String, SubscriptionState> subscriptions = new java.util.concurrent.ConcurrentHashMap<>();

    public RabbitPushConsumer(ConnectionFactory connectionFactory) {
        this.connectionFactory = Objects.requireNonNull(connectionFactory);
        connectionFactory.addConnectionListener(new ConnectionListener() {
            @Override
            public void onCreate(Connection connection) {
                // A new connection is not subscribed until each queue reports ConsumeOkEvent.
            }

            @Override
            public void onClose(Connection connection) {
                connectionLost();
            }

            @Override
            public void onShutDown(ShutdownSignalException signal) {
                connectionLost();
            }

            @Override
            public void onFailed(Exception exception) {
                connectionLost();
            }
        });
    }

    /**
     * Starts a long-lived push consumer. RabbitMQ owns delivery timing; callers only choose a
     * bounded concurrency and settle each delivery manually.
     */
    public SimpleMessageListenerContainer start(String queue, int concurrency, int prefetch,
            Function<ReceivedMessage, DeliveryDisposition> work) {
        return register(queue, container(queue, concurrency, prefetch, work));
    }

    public SimpleMessageListenerContainer startControlled(String queue, int concurrency, ControlledWork work) {
        return register(queue, controlledContainer(queue, concurrency, 1, work, true));
    }

    private SimpleMessageListenerContainer register(String queue, SimpleMessageListenerContainer container) {
        var state = new SubscriptionState(queue, container);
        subscriptions.put(queue, state);
        container.setApplicationEventPublisher(event -> handleEvent(state, event));
        container.afterPropertiesSet();
        try {
            container.start();
        } catch (RuntimeException failure) {
            state.subscribed.set(false);
            throw failure;
        }
        return container;
    }

    /** Hold manual ACK on the listener thread, independently of a potentially blocked handler. */
    public SimpleMessageListenerContainer startGuarded(String queue, int concurrency, int prefetch,
            Duration idle, Function<ReceivedMessage, DeliveryDisposition> work) {
        var guard = new GuardedWork(concurrency * 2, idle);
        return start(queue, concurrency, prefetch, delivery -> guard.run(() -> work.apply(delivery)));
    }

    SimpleMessageListenerContainer container(String queue, int concurrency, int prefetch,
            Function<ReceivedMessage, DeliveryDisposition> work) {
        return controlledContainer(queue, concurrency, prefetch, (message, control) -> work.apply(message), false);
    }

    SimpleMessageListenerContainer controlledContainer(String queue, int concurrency, int prefetch,
            ControlledWork work, boolean controlled) {
        if (queue == null || queue.isBlank() || concurrency < 1 || prefetch < 1) {
            throw new IllegalArgumentException("RabbitMQ push consumer settings are invalid");
        }
        var container = new SimpleMessageListenerContainer(connectionFactory);
        container.setQueueNames(queue);
        container.setAcknowledgeMode(AcknowledgeMode.MANUAL);
        container.setConcurrentConsumers(concurrency);
        container.setMaxConcurrentConsumers(concurrency);
        container.setPrefetchCount(prefetch);
        container.setMissingQueuesFatal(true);
        container.setMessageListener((ChannelAwareMessageListener) (message, channel) -> {
            long deliveryTag = message.getMessageProperties().getDeliveryTag();
            var control = new DeliveryControl(channel);
            DeliveryDisposition outcome;
            try {
                outcome = process(message, received -> work.apply(received, control));
            } catch (GuardedWork.Unavailable lost) {
                if (lost.started()) {
                    control.closeChannel();
                } else {
                    requeueWithBackoff(channel, deliveryTag);
                }
                return;
            }
            if (controlled && !control.isOpen()) {
                return;
            }
            switch (outcome) {
                case DEFERRED -> requeueWithBackoff(channel, deliveryTag);
                case PROCESSED, DUPLICATE, STALE -> channel.basicAck(deliveryTag, false);
            }
        });
        return container;
    }

    @FunctionalInterface
    public interface ControlledWork {
        DeliveryDisposition apply(ReceivedMessage message, DeliveryControl control);
    }

    public static final class DeliveryControl {
        private final Channel channel;
        private final AtomicBoolean closed = new AtomicBoolean();

        private DeliveryControl(Channel channel) {
            this.channel = channel instanceof ChannelProxy proxy ? proxy.getTargetChannel() : channel;
        }

        public boolean isOpen() {
            return !closed.get() && channel.isOpen();
        }

        /** Aborts the original physical delivery channel without settling its unacked message. */
        public void closeChannel() {
            if (closed.compareAndSet(false, true) && channel.isOpen()) {
                try {
                    channel.abort();
                } catch (IOException | RuntimeException failure) {
                    channel.getConnection().abort(1000);
                }
            }
        }
    }

    void handleEvent(String queue, Object event) {
        SubscriptionState state = subscriptions.get(queue);
        if (state != null) {
            handleEvent(state, event);
        }
    }

    private void handleEvent(SubscriptionState state, Object event) {
        if (event instanceof ConsumeOkEvent consumeOk) {
            if (state.queue.equals(consumeOk.getQueue())) {
                state.subscribed.set(true);
            }
        } else if (event instanceof MissingQueueEvent missing) {
            if (state.queue.equals(missing.getQueue())) {
                state.subscribed.set(false);
            }
        } else if (event instanceof ListenerContainerConsumerFailedEvent
                || event instanceof AsyncConsumerStoppedEvent
                || event instanceof AsyncConsumerRestartedEvent
                || event instanceof ListenerContainerConsumerTerminatedEvent) {
            state.subscribed.set(false);
        }
    }

    void connectionLost() {
        subscriptions.values().forEach(state -> state.subscribed.set(false));
    }

    /** Registers a queue and container for tests that exercise subscription state transitions. */
    void track(String queue, SimpleMessageListenerContainer container) {
        subscriptions.put(queue, new SubscriptionState(queue, container));
    }

    @Override
    public Map<String, Boolean> queueSubscriptions() {
        Map<String, Boolean> snapshot = new LinkedHashMap<>();
        subscriptions.forEach((queue, state) -> snapshot.put(queue,
                state.subscribed.get() && state.container.isRunning()
                        && state.container.getActiveConsumerCount() > 0));
        return Collections.unmodifiableMap(snapshot);
    }

    private static final class SubscriptionState {
        private final String queue;
        private final SimpleMessageListenerContainer container;
        private final AtomicBoolean subscribed = new AtomicBoolean();

        private SubscriptionState(String queue, SimpleMessageListenerContainer container) {
            this.queue = queue;
            this.container = container;
        }
    }

    private static DeliveryDisposition process(Message message,
            Function<ReceivedMessage, DeliveryDisposition> work) {
        var properties = message.getMessageProperties();
        String messageId = properties.getMessageId();
        if (messageId == null) {
            return DeliveryDisposition.STALE;
        }
        UUID id;
        try {
            id = UUID.fromString(messageId);
        } catch (IllegalArgumentException invalid) {
            return DeliveryDisposition.STALE;
        }
        try {
            return work.apply(new ReceivedMessage(id, Boolean.TRUE.equals(properties.isRedelivered()),
                    message.getBody()));
        } catch (GuardedWork.Unavailable lost) {
            throw lost;
        } catch (RuntimeException failure) {
            return DeliveryDisposition.DEFERRED;
        }
    }

    private static void requeueWithBackoff(Channel channel, long deliveryTag) throws IOException {
        // Keep the delivery unacknowledged while backing off to limit redelivery during a pause.
        try {
            TimeUnit.SECONDS.sleep(1);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
        channel.basicNack(deliveryTag, false, true);
    }
}
