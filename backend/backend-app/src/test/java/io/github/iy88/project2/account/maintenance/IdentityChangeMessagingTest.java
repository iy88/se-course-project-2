package io.github.iy88.project2.account.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.account.kernel.AccountIdentityChangeService;
import io.github.iy88.project2.account.kernel.AccountIdentityChangeService.IdentityChangeView;
import io.github.iy88.project2.account.kernel.IdentityChangeContract;
import io.github.iy88.project2.account.kernel.IdentityChangeDeliveryEntity.DeliveryExecutionContext;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptKey;
import io.github.iy88.project2.core.async.consumer.ConsumerReceiptStore;
import io.github.iy88.project2.core.async.consumer.DeliveryDisposition;
import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageEnvelopeCodec;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;
import io.github.iy88.project2.core.async.transaction.TransactionRunner;
import io.github.iy88.project2.course.CourseMaintenanceService;
import io.github.iy88.project2.feedback.FeedbackFailure;
import io.github.iy88.project2.feedback.FeedbackHandling;
import io.github.iy88.project2.rabbitmq.ReceivedMessage;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.PlatformTransactionManager;

class IdentityChangeMessagingTest {
    private static final Instant NOW = Instant.parse("2026-12-16T09:00:00Z");
    private static final UUID EPOCH = UUID.randomUUID();
    private static final UUID CHANGE = UUID.randomUUID();
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID COURSE_A = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID COURSE_B = UUID.fromString("00000000-0000-4000-8000-000000000002");

    private final OutboxStore outbox = mock(OutboxStore.class);
    private final RuntimeStateStore runtime = mock(RuntimeStateStore.class);
    private final ConsumerReceiptStore receipts = mock(ConsumerReceiptStore.class);
    private final AccountIdentityChangeService changes = mock(AccountIdentityChangeService.class);
    private final CourseMaintenanceService courses = mock(CourseMaintenanceService.class);
    private final FeedbackHandling feedback = mock(FeedbackHandling.class);
    private final AtomicInteger transactions = new AtomicInteger();
    private final MessageEnvelopeCodec codec = new MessageEnvelopeCodec();
    private final IdentityChangeMessaging messaging = new IdentityChangeMessaging(outbox, runtime, receipts,
            new TransactionRunner() {
                @Override
                public <T> T inTransaction(Supplier<T> work) {
                    transactions.incrementAndGet();
                    return work.get();
                }
            }, changes, courses, feedback, Clock.fixed(NOW, ZoneOffset.UTC), mock(CachingConnectionFactory.class),
            mock(CachingConnectionFactory.class), Duration.ofSeconds(3), IdentityChangeMessaging.Limits.defaults(),
            mock(DataSource.class));

    @BeforeEach
    void setUp() {
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, EPOCH, "test")));
        when(receipts.claim(any(), any())).thenReturn(true);
    }

    @Test
    void commitsOneTransactionPerCourseAndRootOnlyAfterAllObjects() {
        DeliveryExecutionContext context = context("COURSE", 1);
        IdentityChangeView view = view("COURSE", "ACCOUNT_DISABLED", "PENDING");
        when(changes.beginIdentityChange(CHANGE, "COURSE", 1, NOW)).thenReturn(Optional.of(context));
        when(changes.readIdentityChange(CHANGE, "COURSE")).thenReturn(view);
        when(courses.identityChangeCourseIds(ACCOUNT)).thenReturn(List.of(COURSE_B, COURSE_A));
        when(changes.completeIdentityChange(CHANGE, "COURSE", context, NOW)).thenReturn(true);

        assertThat(messaging.processCourse(received(courseEnvelope())))
                .isEqualTo(DeliveryDisposition.PROCESSED);

        var order = inOrder(courses, receipts, changes);
        order.verify(courses).reevaluateIdentityChangeCourse(COURSE_A, ACCOUNT, "ACCOUNT_DISABLED", NOW);
        order.verify(courses).reevaluateIdentityChangeCourse(COURSE_B, ACCOUNT, "ACCOUNT_DISABLED", NOW);
        order.verify(changes).completeIdentityChange(CHANGE, "COURSE", context, NOW);
        verify(receipts).complete(new ConsumerReceiptKey(CHANGE, "identity.changed.course", "root"));
        verify(receipts).complete(new ConsumerReceiptKey(CHANGE, "identity.changed.course", COURSE_A.toString()));
        verify(receipts).complete(new ConsumerReceiptKey(CHANGE, "identity.changed.course", COURSE_B.toString()));
        assertThat(transactions.get()).isEqualTo(4);
        verifyNoInteractions(feedback);
    }

    @Test
    void partialReplaySkipsCommittedObjectReceiptsAndCompletesSourceOnlyAfterRemainingObjects() {
        DeliveryExecutionContext first = context("COURSE", 1);
        DeliveryExecutionContext second = context("COURSE", 2);
        IdentityChangeView view = view("COURSE", "ACCOUNT_DISABLED", "PENDING");
        when(changes.readIdentityChange(CHANGE, "COURSE")).thenReturn(view);
        when(courses.identityChangeCourseIds(ACCOUNT)).thenReturn(List.of(COURSE_A, COURSE_B));
        when(changes.beginIdentityChange(CHANGE, "COURSE", 1, NOW))
                .thenReturn(Optional.of(first), Optional.of(second));
        when(courses.reevaluateIdentityChangeCourse(COURSE_B, ACCOUNT, "ACCOUNT_DISABLED", NOW))
                .thenThrow(new IllegalStateException("transient"))
                .thenReturn(true);

        assertThat(messaging.processCourse(received(courseEnvelope()))).isEqualTo(DeliveryDisposition.DEFERRED);
        verify(changes, never()).completeIdentityChange(any(), any(), any(), any());
        verify(receipts, never()).claim(new ConsumerReceiptKey(CHANGE, "identity.changed.course", "root"), NOW);

        when(receipts.claim(new ConsumerReceiptKey(CHANGE, "identity.changed.course", COURSE_A.toString()),
                NOW)).thenReturn(false);
        when(changes.completeIdentityChange(CHANGE, "COURSE", second, NOW)).thenReturn(true);
        assertThat(messaging.processCourse(received(courseEnvelope()))).isEqualTo(DeliveryDisposition.PROCESSED);

        verify(courses, times(1)).reevaluateIdentityChangeCourse(COURSE_A, ACCOUNT, "ACCOUNT_DISABLED", NOW);
        verify(courses, times(2)).reevaluateIdentityChangeCourse(COURSE_B, ACCOUNT, "ACCOUNT_DISABLED", NOW);
        verify(changes).recordIdentityFailure(eq(CHANGE), eq("COURSE"), eq(first),
                eq("IDENTITY_CHANGE_DELIVERY_FAILED"));
        verify(changes).completeIdentityChange(CHANGE, "COURSE", second, NOW);
    }

    @Test
    void failingCourseConsumerDoesNotBlockFeedbackConsumer() {
        DeliveryExecutionContext course = context("COURSE", 1);
        DeliveryExecutionContext feedbackContext = context("FEEDBACK", 1);
        when(changes.beginIdentityChange(CHANGE, "COURSE", 1, NOW)).thenReturn(Optional.of(course));
        when(changes.readIdentityChange(CHANGE, "COURSE")).thenReturn(
                view("COURSE", "ACCOUNT_DISABLED", "PENDING"));
        when(courses.identityChangeCourseIds(ACCOUNT)).thenThrow(new IllegalStateException("course down"));

        when(changes.beginIdentityChange(CHANGE, "FEEDBACK", 1, NOW))
                .thenReturn(Optional.of(feedbackContext));
        when(changes.readIdentityChange(CHANGE, "FEEDBACK")).thenReturn(
                view("FEEDBACK", "ACCOUNT_DISABLED", "PENDING"));
        UUID feedbackId = UUID.randomUUID();
        when(feedback.identityChangeFeedbackIds(ACCOUNT)).thenReturn(List.of(feedbackId));
        when(changes.completeIdentityChange(CHANGE, "FEEDBACK", feedbackContext, NOW)).thenReturn(true);

        assertThat(messaging.processCourse(received(courseEnvelope()))).isEqualTo(DeliveryDisposition.DEFERRED);
        assertThat(messaging.processFeedback(received(feedbackEnvelope())))
                .isEqualTo(DeliveryDisposition.PROCESSED);
        verify(feedback).reevaluateIdentityChangeFeedback(feedbackId, ACCOUNT, NOW);
        verify(changes).completeIdentityChange(CHANGE, "FEEDBACK", feedbackContext, NOW);
    }

    @Test
    void replaysCompletedDeliveryAsDuplicateAndRejectsInvalidEnvelopes() {
        when(changes.beginIdentityChange(CHANGE, "COURSE", 1, NOW)).thenReturn(Optional.empty());
        when(changes.readIdentityChange(CHANGE, "COURSE")).thenReturn(
                view("COURSE", "ACCOUNT_DISABLED", "COMPLETED"));
        assertThat(messaging.processCourse(received(courseEnvelope()))).isEqualTo(DeliveryDisposition.DUPLICATE);
        verify(courses, never()).reevaluateIdentityChangeCourse(any(), any(), any(), any());

        MessageEnvelope valid = courseEnvelope();
        assertThat(messaging.processCourse(new ReceivedMessage(valid.messageId(), false, new byte[] {0})))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processCourse(new ReceivedMessage(UUID.randomUUID(), false, codec.encode(valid))))
                .isEqualTo(DeliveryDisposition.STALE);
        assertThat(messaging.processFeedback(received(valid))).isEqualTo(DeliveryDisposition.STALE);
        MessageEnvelope malformed = new MessageEnvelope(valid.messageId(), EPOCH, MessageKind.EVENT, "1",
                "account", "identity_change", ACCOUNT, 1, CHANGE, valid.destination(), valid.routingKey(),
                1, UUID.randomUUID().toString(), null, null);
        assertThat(messaging.processCourse(received(malformed))).isEqualTo(DeliveryDisposition.STALE);
    }

    @Test
    void fencesClosedRuntimeAndStaleRecoveryEpoch() {
        MessageEnvelope valid = courseEnvelope();
        when(runtime.current()).thenReturn(Optional.empty());
        assertThat(messaging.processCourse(received(valid))).isEqualTo(DeliveryDisposition.DEFERRED);
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, EPOCH, "test")));
        assertThat(messaging.processCourse(received(valid))).isEqualTo(DeliveryDisposition.DEFERRED);
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, UUID.randomUUID(), "test")));
        assertThat(messaging.processCourse(received(valid))).isEqualTo(DeliveryDisposition.STALE);
        verifyNoInteractions(changes);
    }

    @Test
    void feedbackFailureCodeIsRecordedWithoutCompletingRoot() {
        DeliveryExecutionContext context = context("FEEDBACK", 1);
        when(changes.beginIdentityChange(CHANGE, "FEEDBACK", 1, NOW)).thenReturn(Optional.of(context));
        when(changes.readIdentityChange(CHANGE, "FEEDBACK")).thenReturn(
                view("FEEDBACK", "QUALIFICATION_APPROVED", "PENDING"));
        UUID feedbackId = UUID.randomUUID();
        when(feedback.identityChangeFeedbackIds(ACCOUNT)).thenReturn(List.of(feedbackId));
        doThrow(new FeedbackFailure(503, "FEEDBACK_UNAVAILABLE", "unavailable"))
                .when(feedback).reevaluateIdentityChangeFeedback(feedbackId, ACCOUNT, NOW);

        assertThat(messaging.processFeedback(received(feedbackEnvelope())))
                .isEqualTo(DeliveryDisposition.DEFERRED);
        verify(changes).recordIdentityFailure(CHANGE, "FEEDBACK", context, "FEEDBACK_UNAVAILABLE");
        verify(changes, never()).completeIdentityChange(any(), any(), any(), any());
    }

    @Test
    void messagingConfigurationRequiresRabbitBrokerConfiguration() {
        var config = new IdentityChangeMessagingConfiguration();
        assertThatThrownBy(() -> config.identityChangeMessaging(mock(OutboxStore.class),
                mock(RuntimeStateStore.class), mock(ConsumerReceiptStore.class),
                mock(PlatformTransactionManager.class), mock(AccountIdentityChangeService.class),
                mock(CourseMaintenanceService.class), mock(FeedbackHandling.class), new MockEnvironment(),
                mock(DataSource.class)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("RABBITMQ_HOST");
    }

    private static DeliveryExecutionContext context(String consumer, int epoch) {
        return new DeliveryExecutionContext(CHANGE, consumer, 1, epoch, UUID.randomUUID(), NOW);
    }

    private static IdentityChangeView view(String consumer, String changeType, String status) {
        return new IdentityChangeView(CHANGE, ACCOUNT, changeType, "停用原因", NOW, consumer, status, 1, 1,
                UUID.randomUUID(), 1, NOW.plusSeconds(300), null, null);
    }

    private static MessageEnvelope courseEnvelope() {
        return envelope(IdentityChangeContract.COURSE_ROUTE,
                IdentityChangeContract.COURSE_ROUTING_KEY);
    }

    private static MessageEnvelope feedbackEnvelope() {
        return envelope(IdentityChangeContract.FEEDBACK_ROUTE,
                IdentityChangeContract.FEEDBACK_ROUTING_KEY);
    }

    private static MessageEnvelope envelope(io.github.iy88.project2.core.async.outbox.OutboxRoute route,
            String routingKey) {
        return new MessageEnvelope(UUID.randomUUID(), EPOCH, MessageKind.EVENT, "1",
                IdentityChangeContract.PRODUCER, IdentityChangeContract.SOURCE_TYPE, ACCOUNT, 2, CHANGE,
                route.destination(), routingKey, 1, CHANGE.toString(), null, null);
    }

    private ReceivedMessage received(MessageEnvelope envelope) {
        return new ReceivedMessage(envelope.messageId(), false, codec.encode(envelope));
    }
}
