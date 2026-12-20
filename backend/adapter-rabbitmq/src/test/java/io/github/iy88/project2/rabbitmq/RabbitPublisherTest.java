package io.github.iy88.project2.rabbitmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpException;
import org.springframework.amqp.rabbit.connection.Connection;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;

class RabbitPublisherTest {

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
