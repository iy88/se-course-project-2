package io.github.iy88.project2.statistics.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.rabbitmq.RabbitPushConsumer;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;
import io.github.iy88.project2.statistics.QuestionActivityPort;
import io.github.iy88.project2.statistics.QuestionActivityProjector;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.mock.env.MockEnvironment;

class QuestionActivityMessagingTest {
    private final UUID epoch = UUID.randomUUID();
    private final UUID event = UUID.randomUUID();
    private final UUID session = UUID.randomUUID();
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final ConsumerReceiptStore receipts = mock(ConsumerReceiptStore.class);
    private final QuestionActivityPort facts = mock(QuestionActivityPort.class);
    private final QuestionActivityProjector projector = mock(QuestionActivityProjector.class);

    @Test
    void registeredShardCallbackChecksRouteAndReferenceBeforeCounting() {
        var messaging = messaging();
        var push = mock(RabbitPushConsumer.class);
        messaging.subscribe(push, 2);
        ArgumentCaptor<Function<ReceivedMessage, DeliveryDisposition>> callback = ArgumentCaptor.captor();
        verify(push).start(eq("project2.event.qa.question-accepted.statistics.0"), eq(1), eq(1), any());
        verify(push).start(eq("project2.event.qa.question-accepted.statistics.1"), eq(1), eq(1), callback.capture());
        var receive = callback.getValue();
        assertThat(receive.apply(message(0, event))).isEqualTo(DeliveryDisposition.STALE);
        assertThat(receive.apply(message(1, UUID.randomUUID()))).isEqualTo(DeliveryDisposition.STALE);
        verifyNoInteractions(runtime, facts, receipts, projector);

        var ask = ask(session);
        when(facts.read(event)).thenReturn(ask);
        when(receipts.claim(any(), any())).thenReturn(true, false);
        assertThat(receive.apply(message(1, event))).isEqualTo(DeliveryDisposition.PROCESSED);
        assertThat(receive.apply(message(1, event))).isEqualTo(DeliveryDisposition.DUPLICATE);
        verify(projector).consume(ask);
        verify(receipts).complete(any());
    }

    @Test
    void configuredQueuesStayIdleUntilTheQuestionReaderIsAvailable() {
        var beans = new DefaultListableBeanFactory();
        var settings = new MockEnvironment().withProperty("QA_MQ_SHARD_COUNT", "2");
        var messaging = new QuestionActivityMessaging(runtime, receipts, mock(TransactionRunner.class),
                beans.getBeanProvider(QuestionActivityPort.class), projector, Clock.systemUTC(), settings);
        messaging.start();
        messaging.close();
        verifyNoInteractions(runtime, receipts, projector);
    }

    @Test
    void differentSessionCannotCompleteReceipt() {
        when(receipts.claim(any(), any())).thenReturn(true);
        when(facts.read(event)).thenReturn(ask(UUID.randomUUID()));
        assertThat(messaging().process(message(0, event), "qa.question-accepted.statistics.0"))
                .isEqualTo(DeliveryDisposition.DEFERRED);
        verify(receipts, never()).complete(any());
        verifyNoInteractions(projector);
    }

    private QuestionActivityMessaging messaging() {
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("qa", facts);
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, epoch, "1")));
        TransactionRunner transactions = new TransactionRunner() {
            @Override
            public <T> T inTransaction(Supplier<T> work) {
                return work.get();
            }
        };
        return new QuestionActivityMessaging(runtime, receipts, transactions, beans.getBeanProvider(QuestionActivityPort.class),
                projector, Clock.systemUTC(), new MockEnvironment());
    }

    private QuestionActivityPort.QuestionActivity ask(UUID source) {
        return new QuestionActivityPort.QuestionActivity(event, UUID.randomUUID(), "STUDENT", true, source,
                UUID.randomUUID(), UUID.randomUUID(), null, null, null, Instant.now());
    }

    private ReceivedMessage message(int shard, UUID ref) {
        var envelope = new MessageEnvelope(UUID.randomUUID(), epoch, MessageKind.EVENT, "1", "qa",
                "qa.question-activity", session, 1, event, "project2.event", "qa.question-accepted.statistics." + shard,
                1, ref.toString(), null, null);
        return new ReceivedMessage(envelope.messageId(), false, new MessageEnvelopeCodec().encode(envelope));
    }
}
