package io.github.iy88.project2.rabbitmq;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.message.MessagePublisher.Publication;
import io.github.iy88.project2.core.async.outbox.PublishOutcome;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.amqp.AmqpException;
import org.junit.jupiter.api.Test;

class OutboxRabbitTransportTest {
    private Publication publication() {
        var eventId = UUID.randomUUID();
        return new Publication(new MessageEnvelope(UUID.randomUUID(), UUID.randomUUID(), MessageKind.EVENT,
                "1", "qa", "qa.question-activity", UUID.randomUUID(), 1, eventId, "project2.event",
                "qa.question-accepted.statistics.0", 1, eventId.toString(), null, null), new byte[] {1});
    }

    @Test
    void submitsBothBeforeWaitingAndMapsReverseConfirmsToTheOriginalSend() {
        RabbitPublisher publisher = mock(RabbitPublisher.class);
        when(publisher.onChannel(any())).thenAnswer(invocation -> invocation.getArgument(0, Supplier.class).get());
        var transport = new OutboxRabbitTransport(publisher, Duration.ofSeconds(1));
        var first = publication();
        var second = publication();
        var firstAck = new CompletableFuture<RabbitPublisher.Outcome>();
        var checks = new AtomicInteger();
        when(publisher.send(any(), any(), eq(first.envelope().messageId()), any(), any())).thenAnswer(call -> {
            assertThat(checks.get()).isOne();
            return firstAck.completeOnTimeout(RabbitPublisher.Outcome.UNKNOWN, 2, java.util.concurrent.TimeUnit.SECONDS);
        });
        when(publisher.send(any(), any(), eq(second.envelope().messageId()), any(), any())).thenAnswer(call -> {
            assertThat(checks.get()).isEqualTo(2);
            var secondAck = CompletableFuture.completedFuture(RabbitPublisher.Outcome.REJECTED);
            firstAck.complete(RabbitPublisher.Outcome.CONFIRMED);
            return secondAck;
        });
        assertThat(transport.publishBatch(List.of(first, second), checks::incrementAndGet))
                .containsExactly(PublishOutcome.CONFIRMED, PublishOutcome.REJECTED);
    }

    @Test
    void openingChannelFailureLeavesEachMessageRetryable() {
        RabbitPublisher publisher = mock(RabbitPublisher.class);
        when(publisher.onChannel(any())).thenThrow(new AmqpException("broker unavailable"));
        var transport = new OutboxRabbitTransport(publisher, Duration.ofSeconds(1));
        assertThat(transport.publishBatch(List.of(publication(), publication()), () -> { }))
                .containsExactly(PublishOutcome.UNKNOWN, PublishOutcome.UNKNOWN);
    }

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
