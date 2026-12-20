package io.github.iy88.project2.qa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.core.async.message.MessageEnvelope;
import io.github.iy88.project2.core.async.message.MessageIntent;
import io.github.iy88.project2.core.async.message.MessageKind;
import io.github.iy88.project2.core.async.outbox.OutboxStore;
import io.github.iy88.project2.core.async.runtime.AsyncRuntimeState;
import io.github.iy88.project2.core.async.runtime.RuntimeStateStore;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class QaUnitTest {
    @Test
    void plainTextStripsMarkdownAndTruncatesSafely() {
        assertThat(QaSnapshotAssembler.plainText(null)).isEmpty();
        assertThat(QaSnapshotAssembler.plainText("""
                ```java
                System.out.println("hidden");
                ```
                # 标题 **重点**
                ![图](https://example.test/a.png) [链接](https://example.test/b) <b>文本</b>
                """)).isEqualTo("标题 重点 图 链接 文本");
        String longText = "😀".repeat(66);
        QaSessionEntity session = QaSessionEntity.create(UUID.randomUUID(), UUID.randomUUID(), "DIRECT",
                "{\"type\":\"DIRECT\"}", null, null, null, Instant.now());
        assertThat(QaOriginCodec.decode(session).type()).isEqualTo("DIRECT");
        assertThat(QaSnapshotAssembler.plainText(longText).codePointCount(0,
                QaSnapshotAssembler.plainText(longText).length())).isEqualTo(66);
    }

    @Test
    void originSnapshotCodecRoundTripsTitlesAndRejectsMalformedJson() {
        QaPorts.OriginSnapshot origin = new QaPorts.OriginSnapshot(QaPorts.OriginType.SECTION,
                UUID.randomUUID(), UUID.randomUUID(), null,
                new QaViews.TitleSnapshots("课程", "章节", null));
        QaSessionEntity session = QaSessionEntity.create(UUID.randomUUID(), UUID.randomUUID(),
                "SECTION", QaOriginCodec.encode(origin), origin.courseId(), origin.sectionId(), null,
                Instant.now());
        QaViews.OriginView decoded = QaOriginCodec.decode(session);
        assertThat(decoded.type()).isEqualTo("SECTION");
        assertThat(decoded.courseId()).isEqualTo(origin.courseId());
        assertThat(decoded.sectionId()).isEqualTo(origin.sectionId());
        assertThat(decoded.titleSnapshots().courseTitle()).isEqualTo("课程");
        assertThat(decoded.titleSnapshots().sectionTitle()).isEqualTo("章节");
        assertThat(QaOriginCodec.snapshot(decoded).type()).isEqualTo(QaPorts.OriginType.SECTION);

        QaSessionEntity fallback = QaSessionEntity.create(UUID.randomUUID(), UUID.randomUUID(),
                "DIRECT", "{}", null, null, null, Instant.now());
        assertThat(QaOriginCodec.decode(fallback).type()).isEqualTo("DIRECT");
        QaSessionEntity malformed = QaSessionEntity.create(UUID.randomUUID(), UUID.randomUUID(),
                "DIRECT", "{not-json", null, null, null, Instant.now());
        assertThatThrownBy(() -> QaOriginCodec.decode(malformed)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void activityOutboxFailsClosedWithoutDependenciesAndUsesTheProvidedRoute() {
        QaPorts.QuestionActivity activity = new QaPorts.QuestionActivity(UUID.randomUUID(),
                UUID.randomUUID(), "STUDENT", true, UUID.randomUUID(), UUID.randomUUID(),
                UUID.randomUUID(), null, null, null, Instant.now());
        assertThatThrownBy(() -> new QaActivityOutbox((OutboxStore) null, (RuntimeStateStore) null,
                (QaPorts.ActivityRouter) null).publish(activity))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));

        OutboxStore outbox = mock(OutboxStore.class);
        RuntimeStateStore runtime = mock(RuntimeStateStore.class);
        QaPorts.ActivityRouter router = mock(QaPorts.ActivityRouter.class);
        when(router.destination()).thenReturn("project2.event");
        when(router.routingKey(activity.eventId()))
                .thenReturn("qa.question-accepted.statistics.7");
        assertThatThrownBy(() -> new QaActivityOutbox(outbox, runtime, null).publish(activity))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.FENCED, UUID.randomUUID(), "v1")));
        assertThatThrownBy(() -> new QaActivityOutbox(outbox, runtime, router).publish(activity))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));

        UUID epoch = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(
                AsyncRuntimeState.GateState.OPEN, epoch, "v1")));
        new QaActivityOutbox(outbox, runtime, router).publish(activity);
        ArgumentCaptor<MessageIntent> captor = ArgumentCaptor.forClass(MessageIntent.class);
        verify(outbox).persist(captor.capture());
        MessageEnvelope envelope = captor.getValue().envelope();
        assertThat(envelope.recoveryEpoch()).isEqualTo(epoch);
        assertThat(envelope.kind()).isEqualTo(MessageKind.EVENT);
        assertThat(envelope.schemaVersion()).isEqualTo("1");
        assertThat(envelope.producer()).isEqualTo("qa");
        assertThat(envelope.sourceType()).isEqualTo("qa.question-activity");
        assertThat(envelope.destination()).isEqualTo("project2.event");
        assertThat(envelope.routingKey()).isEqualTo("qa.question-accepted.statistics.7");
        assertThat(envelope.sourceId()).isEqualTo(activity.sessionId());
        assertThat(envelope.sourceVersion()).isEqualTo(1L);
        assertThat(envelope.eventOrTaskId()).isEqualTo(activity.eventId());
        assertThat(envelope.payloadRef()).isEqualTo(activity.eventId().toString());
        assertThat(captor.getValue().dedupeDigest())
                .isEqualTo("qa-question-activity:" + activity.eventId());
    }

    @Test
    void failureFactoriesExposeStableCodesAndRetryHints() {
        QaViews.SessionSnapshot snapshot = new QaViews.SessionSnapshot(UUID.randomUUID(),
                new QaViews.OriginView("DIRECT", null, null, null,
                        new QaViews.TitleSnapshots(null, null, null)),
                "1", "1", null, null, Instant.now(), "X", java.util.List.of(), java.util.List.of(),
                QaViews.ContextUsage.unavailable(), java.util.List.of());
        assertThat(QaFailure.input("field").status()).isEqualTo(422);
        assertThat(QaFailure.badRequest("bad").status()).isEqualTo(400);
        assertThat(QaFailure.notFound().status()).isEqualTo(404);
        assertThat(QaFailure.forbidden().status()).isEqualTo(403);
        assertThat(QaFailure.sessionArchived(snapshot).details()).containsKey("snapshot");
        assertThat(QaFailure.historyChanged(snapshot).details()).containsKey("snapshot");
        assertThat(QaFailure.generationInProgress(null).code()).isEqualTo("GENERATION_IN_PROGRESS");
        assertThat(QaFailure.requestIdReused().code()).isEqualTo("REQUEST_ID_REUSED");
        assertThat(QaFailure.contextLimitExceeded().status()).isEqualTo(422);
        assertThat(QaFailure.contextCountUnavailable().status()).isEqualTo(503);
        assertThat(QaFailure.budgetExhausted(3L).retryAfterSeconds()).isEqualTo(3L);
        assertThat(QaFailure.budgetConcurrencyLimited().code())
                .isEqualTo("MODEL_BUDGET_CONCURRENCY_LIMITED");
        assertThat(QaFailure.unavailable().status()).isEqualTo(503);
        assertThat(QaFailure.sessionDeleted().code()).isEqualTo("SESSION_DELETED");
        assertThat(QaFailure.targetNotFeedbackable().code()).isEqualTo("QA_TARGET_NOT_FEEDBACKABLE");
    }
}
