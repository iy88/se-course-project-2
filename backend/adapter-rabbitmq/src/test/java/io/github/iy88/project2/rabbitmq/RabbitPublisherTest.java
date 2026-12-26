package io.github.iy88.project2.rabbitmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import java.time.Duration;
import org.springframework.amqp.core.ReturnedMessage;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

class RabbitPublisherTest {

    @Test
    void confirmsAreIndependentAndLateAckCannotOverwriteTimeout() {
        var accepted = new CorrelationData();
        var returned = new CorrelationData();
        var rejected = new CorrelationData();
        var expired = new CorrelationData();
        var failure = new CorrelationData();
        var timeout = Duration.ofSeconds(3);
        var first = RabbitPublisher.confirmation(accepted, timeout);
        var second = RabbitPublisher.confirmation(returned, timeout);
        var third = RabbitPublisher.confirmation(rejected, timeout);
        var fourth = RabbitPublisher.confirmation(expired, Duration.ofMillis(1));
        var fifth = RabbitPublisher.confirmation(failure, timeout);
        rejected.getFuture().complete(new CorrelationData.Confirm(false, "nack"));
        returned.setReturned(mock(ReturnedMessage.class));
        returned.getFuture().complete(new CorrelationData.Confirm(true, null));
        failure.getFuture().completeExceptionally(new IllegalStateException("closed"));
        assertThat(first).isNotDone();
        accepted.getFuture().complete(new CorrelationData.Confirm(true, null));
        assertThat(first.join()).isEqualTo(RabbitPublisher.Outcome.CONFIRMED);
        assertThat(second.join()).isEqualTo(RabbitPublisher.Outcome.UNROUTABLE);
        assertThat(third.join()).isEqualTo(RabbitPublisher.Outcome.REJECTED);
        assertThat(fourth.join()).isEqualTo(RabbitPublisher.Outcome.UNKNOWN);
        assertThat(fifth.join()).isEqualTo(RabbitPublisher.Outcome.UNKNOWN);
        expired.getFuture().complete(new CorrelationData.Confirm(true, null));
        assertThat(fourth.join()).isEqualTo(RabbitPublisher.Outcome.UNKNOWN);
    }

    @Test
    void readinessRequiresAnOpenPublishingChannel() throws Exception {
        var connectionFactory = mock(ConnectionFactory.class);
        var connection = mock(Connection.class);
        var channel = mock(Channel.class);
        when(connectionFactory.createConnection()).thenReturn(connection);
        when(connection.createChannel(false)).thenReturn(channel);
        when(channel.isOpen()).thenReturn(true);
        var publisher = new RabbitPublisher(connectionFactory);

        assertThat(publisher.isReady()).isTrue();
        when(channel.isOpen()).thenReturn(false);
        assertThat(publisher.isReady()).isFalse();
        when(connectionFactory.createConnection()).thenThrow(new AmqpException("broker unavailable"));
        assertThat(publisher.isReady()).isFalse();
    }
}
