package io.github.iy88.project2.rabbitmq;

import static org.assertj.core.api.Assertions.assertThat;

import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Delivery;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;

class RabbitPublisherIT {

    @Test
    void confirmsRoutesReturnsAndRedeliversUntilAcknowledged() throws Exception {
        var client = testConnectionFactory();
        var publisherConnection = new CachingConnectionFactory(client);
        publisherConnection.setPublisherConfirmType(CachingConnectionFactory.ConfirmType.CORRELATED);
        publisherConnection.setPublisherReturns(true);
        var publisher = new RabbitPublisher(publisherConnection);
        var exchange = "project2.event";
        var queue = "project2.event.sk03." + UUID.randomUUID();
        var routingKey = "sk03." + UUID.randomUUID() + ".0";
        var timeout = Duration.ofSeconds(5);
        var id = UUID.randomUUID();
        byte[] envelope = {'{', '}'};

        try (var connection = testConnectionFactory("RABBITMQ_ADMIN").newConnection();
                var topology = connection.createChannel();
                var consumerConnection = testConnectionFactory("RABBITMQ_CONSUMER").newConnection()) {
            try {
                topology.queueDeclare(queue, true, false, false,
                        Map.of("x-queue-type", "quorum", "x-quorum-initial-group-size", 1,
                                "x-single-active-consumer", true));
                topology.queueBind(queue, exchange, routingKey);

                assertThat(publisher.publish(exchange, "missing", UUID.randomUUID(), envelope, timeout))
                        .isEqualTo(RabbitPublisher.Outcome.UNROUTABLE);
                assertThat(publisher.publish(exchange, routingKey, id, envelope, timeout))
                        .isEqualTo(RabbitPublisher.Outcome.CONFIRMED);

                try (var channel = consumerConnection.createChannel()) {
                    var first = awaitDelivery(channel, queue, timeout);
                    assertThat(first.getProperties().getMessageId()).isEqualTo(id.toString());
                    assertThat(first.getProperties().getDeliveryMode()).isEqualTo(2);
                    assertThat(first.getBody()).isEqualTo(envelope);
                }
                try (var channel = consumerConnection.createChannel()) {
                    var retry = awaitDelivery(channel, queue, timeout);
                    assertThat(retry.getEnvelope().isRedeliver()).isTrue();
                    assertThat(retry.getProperties().getMessageId()).isEqualTo(id.toString());
                    channel.basicAck(retry.getEnvelope().getDeliveryTag(), false);
                    channel.basicQos(1);
                    assertThat(channel.messageCount(queue)).isZero();
                }
            } finally {
                topology.queueDelete(queue);
            }
        } finally {
            publisherConnection.destroy();
        }
    }

    private static com.rabbitmq.client.ConnectionFactory testConnectionFactory() throws Exception {
        return testConnectionFactory("RABBITMQ_PUBLISHER");
    }

    private static com.rabbitmq.client.ConnectionFactory testConnectionFactory(String prefix) throws Exception {
        String envFile = System.getProperty("it.envFile");
        assertThat(envFile).as("Path to the isolated integration environment file").isNotBlank();
        var properties = new Properties();
        try (var reader = Files.newBufferedReader(Path.of(envFile))) {
            properties.load(reader);
        }

        String host = properties.getProperty("RABBITMQ_HOST");
        String vhost = properties.getProperty("RABBITMQ_VHOST");
        assertThat(host).isIn("127.0.0.1", "::1");
        assertThat(vhost).startsWith("sk03-");
        var client = new com.rabbitmq.client.ConnectionFactory();
        client.setHost(host);
        client.setPort(Integer.parseInt(properties.getProperty("RABBITMQ_PORT")));
        client.setVirtualHost(vhost);
        client.setUsername(properties.getProperty(prefix + "_USERNAME"));
        client.setPassword(properties.getProperty(prefix + "_PASSWORD"));
        client.setAutomaticRecoveryEnabled(false);
        return client;
    }

    private static Delivery awaitDelivery(Channel channel, String queue, Duration timeout) throws Exception {
        var delivery = new CompletableFuture<Delivery>();
        channel.basicQos(1);
        channel.basicConsume(queue, false, (tag, message) -> delivery.complete(message), tag -> {});
        return delivery.get(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }
}
