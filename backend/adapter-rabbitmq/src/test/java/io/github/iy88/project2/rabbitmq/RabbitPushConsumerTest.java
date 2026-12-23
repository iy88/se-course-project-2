package io.github.iy88.project2.rabbitmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import com.rabbitmq.client.Channel;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.runtime.GuardedWork;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.AcknowledgeMode;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionListener;
import org.springframework.amqp.rabbit.listener.ConsumeOkEvent;
import org.springframework.amqp.rabbit.listener.ListenerContainerConsumerFailedEvent;
import org.springframework.amqp.rabbit.listener.SimpleMessageListenerContainer;
import org.springframework.amqp.rabbit.listener.api.ChannelAwareMessageListener;

class RabbitPushConsumerTest {

    @Test
    void configuresManualBoundedConsumptionAndSettlesEachDelivery() throws Exception {
        var disposition = new AtomicReference<>(DeliveryDisposition.PROCESSED);
        var consumer = new RabbitPushConsumer(mock(ConnectionFactory.class));
        var container = consumer.container("account.email", 2, 3, message -> disposition.get());
        try {
            assertThat(container.getQueueNames()).containsExactly("account.email");
            assertThat(container.getAcknowledgeMode()).isEqualTo(AcknowledgeMode.MANUAL);

            var listener = (ChannelAwareMessageListener) container.getMessageListener();
            var channel = mock(Channel.class);
            listener.onMessage(message("1", UUID.randomUUID().toString()), channel);
            verify(channel).basicAck(1, false);

            disposition.set(DeliveryDisposition.DEFERRED);
            listener.onMessage(message("2", UUID.randomUUID().toString()), channel);
            verify(channel).basicNack(2, false, true);

            listener.onMessage(message("3", "not-a-uuid"), channel);
            verify(channel).basicAck(3, false);
        } finally {
            container.destroy();
        }
    }

    @Test
    void abortedTaskChannelLeavesTheOriginalDeliveryForBrokerRedelivery() throws Exception {
        var consumer = new RabbitPushConsumer(mock(ConnectionFactory.class));
        var channel = mock(Channel.class);
        when(channel.isOpen()).thenReturn(true);
        var container = consumer.controlledContainer("semantic.task", 1, 1, (message, control) -> {
            control.closeChannel();
            return DeliveryDisposition.PROCESSED;
        }, true);
        try {
            var listener = (ChannelAwareMessageListener) container.getMessageListener();
            listener.onMessage(message("1", UUID.randomUUID().toString()), channel);
            verify(channel).abort();
            verify(channel, never()).basicAck(1, false);
            verify(channel, never()).basicNack(1, false, true);
        } finally {
            container.destroy();
        }
    }

    @Test
    void fullGuardedCapacityRequeuesAfterBackoffWithoutAcknowledgingOrClosingTheChannel() throws Exception {
        var guard = new GuardedWork(1, Duration.ofSeconds(30));
        var release = new CompletableFuture<Void>();
        var consumer = new RabbitPushConsumer(mock(ConnectionFactory.class));
        var channel = mock(Channel.class);
        when(channel.isOpen()).thenReturn(true);
        var container = consumer.controlledContainer("semantic.task", 1, 1,
                (message, control) -> guard.run(() -> DeliveryDisposition.PROCESSED), true);
        try {
            assertThatThrownBy(() -> guard.run(() -> {
                GuardedWork.claimCurrent(Duration.ofMillis(100));
                return release.join();
            })).isInstanceOf(GuardedWork.Unavailable.class);
            var listener = (ChannelAwareMessageListener) container.getMessageListener();
            long started = System.nanoTime();
            listener.onMessage(message("1", UUID.randomUUID().toString()), channel);

            assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofSeconds(1));
            verify(channel).basicNack(1, false, true);
            verify(channel, never()).basicAck(1, false);
            verify(channel, never()).abort();
        } finally {
            release.complete(null);
            container.destroy();
        }
    }

    @Test
    void rejectsInvalidConsumerSettings() {
        var consumer = new RabbitPushConsumer(mock(ConnectionFactory.class));
        assertThat(org.assertj.core.api.Assertions.catchThrowable(() ->
                consumer.container("", 1, 1, message -> DeliveryDisposition.PROCESSED)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reportsOnlyQueuesWithAnActiveBrokerSubscription() {
        var consumer = new RabbitPushConsumer(mock(ConnectionFactory.class));
        var container = mock(SimpleMessageListenerContainer.class);
        when(container.isRunning()).thenReturn(true);
        when(container.getActiveConsumerCount()).thenReturn(1);
        String queue = "project2.task.runtime.recover";
        consumer.track(queue, container);

        assertThat(consumer.queueSubscriptions()).containsEntry(queue, false);
        consumer.handleEvent(queue, new ConsumeOkEvent(container, queue, "consumer-tag"));
        assertThat(consumer.queueSubscriptions()).containsEntry(queue, true);

        consumer.connectionLost();
        assertThat(consumer.queueSubscriptions()).containsEntry(queue, false);
        consumer.handleEvent(queue, new ConsumeOkEvent(container, queue, "consumer-tag"));
        assertThat(consumer.queueSubscriptions()).containsEntry(queue, true);

        consumer.handleEvent(queue, new ListenerContainerConsumerFailedEvent(
                container, "connection lost", new IllegalStateException("disconnect"), false));
        assertThat(consumer.queueSubscriptions()).containsEntry(queue, false);
        consumer.handleEvent(queue, new ConsumeOkEvent(container, queue, "consumer-tag"));
        when(container.isRunning()).thenReturn(false);
        assertThat(consumer.queueSubscriptions()).containsEntry(queue, false);
    }

    @Test
    void clearsSubscriptionsWhenTheSharedConnectionClosedOrFailed() {
        var connectionFactory = mock(ConnectionFactory.class);
        ArgumentCaptor<ConnectionListener> captured = ArgumentCaptor.forClass(ConnectionListener.class);
        var consumer = new RabbitPushConsumer(connectionFactory);
        verify(connectionFactory).addConnectionListener(captured.capture());
        var container = mock(SimpleMessageListenerContainer.class);
        when(container.isRunning()).thenReturn(true);
        when(container.getActiveConsumerCount()).thenReturn(1);
        String queue = "project2.task.runtime.recover";
        consumer.track(queue, container);

        captured.getValue().onCreate(mock(Connection.class));
        consumer.handleEvent(queue, new ConsumeOkEvent(container, queue, "consumer-tag"));
        assertThat(consumer.queueSubscriptions()).containsEntry(queue, true);

        captured.getValue().onShutDown(null);
        assertThat(consumer.queueSubscriptions()).containsEntry(queue, false);
        consumer.handleEvent(queue, new ConsumeOkEvent(container, queue, "consumer-tag"));
        captured.getValue().onClose(mock(Connection.class));
        assertThat(consumer.queueSubscriptions()).containsEntry(queue, false);
        consumer.handleEvent(queue, new ConsumeOkEvent(container, queue, "consumer-tag"));
        captured.getValue().onFailed(new IllegalStateException("disconnect"));
        assertThat(consumer.queueSubscriptions()).containsEntry(queue, false);
    }

    private static Message message(String deliveryTag, String messageId) {
        var properties = new MessageProperties();
        properties.setDeliveryTag(Long.parseLong(deliveryTag));
        properties.setMessageId(messageId);
        return new Message("payload".getBytes(StandardCharsets.UTF_8), properties);
    }
}
