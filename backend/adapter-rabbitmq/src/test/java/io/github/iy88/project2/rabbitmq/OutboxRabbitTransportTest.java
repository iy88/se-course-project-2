package io.github.iy88.project2.rabbitmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OutboxRabbitTransportTest {
    @Test
    void publishesProjectEventDestinationsOnTheTopicExchange() throws Exception {
        RabbitPublisher publisher = mock(RabbitPublisher.class);
        when(publisher.publish(any(), any(), any(), any(), any()))
                .thenReturn(RabbitPublisher.Outcome.CONFIRMED);
        var transport = new OutboxRabbitTransport(publisher, Duration.ofSeconds(1));
        var eventId = UUID.randomUUID();
        var envelope = new MessageEnvelope(UUID.randomUUID(), UUID.randomUUID(), MessageKind.EVENT,
                "1", "qa", "qa.question-activity", UUID.randomUUID(), 1, eventId, "project2.event",
                "qa.question-accepted.statistics.0", 1, eventId.toString(), null, null);
        byte[] body = {1};

        assertThat(transport.publish(envelope, body)).isEqualTo(PublishOutcome.CONFIRMED);
        verify(publisher).publish(eq("project2.event"), eq("qa.question-accepted.statistics.0"),
                eq(envelope.messageId()), eq(body), eq(Duration.ofSeconds(1)));
    }
}
