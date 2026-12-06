package io.github.iy88.project2.rabbitmq;

import java.util.Arrays;
import java.util.UUID;

public record ReceivedMessage(UUID messageId, boolean redelivered, byte[] body) {

    public ReceivedMessage {
        if (messageId == null) {
            throw new IllegalArgumentException("RabbitMQ delivery must include messageId");
        }
        body = Arrays.copyOf(body, body.length);
    }

    @Override
    public byte[] body() {
        return Arrays.copyOf(body, body.length);
    }
}
