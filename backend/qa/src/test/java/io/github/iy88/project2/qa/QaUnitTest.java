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
import java.util.List;
import java.util.Map;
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
        assertThat(QaSnapshotAssembler.plainText(longText).codePointCount(0,
                QaSnapshotAssembler.plainText(longText).length())).isEqualTo(66);
    }

    @Test
    void originSnapshotCodecRoundTripsFrozenOriginAndRejectsIncompleteSnapshots() {
        QaPorts.OriginSnapshot origin = new QaPorts.OriginSnapshot(QaPorts.OriginType.SECTION, UUID.randomUUID(), UUID.randomUUID(), null, new QaViews.TitleSnapshots("课程", "章节", null));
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

        var material = new QaPorts.OriginSnapshot(QaPorts.OriginType.MATERIAL, origin.courseId(),
                origin.sectionId(), UUID.randomUUID(), new QaViews.TitleSnapshots("课程", "小节", "资料"));
        var fromSection = QaSessionEntity.create(UUID.randomUUID(), UUID.randomUUID(), "MATERIAL",
                QaOriginCodec.encode(material), material.courseId(), null, material.materialVersionId(), Instant.now());
        assertThat(QaOriginCodec.snapshot(QaOriginCodec.decode(fromSection))).isEqualTo(material);

        QaSessionEntity direct = QaSessionEntity.create(UUID.randomUUID(), UUID.randomUUID(),
                "DIRECT", "{\"type\":\"DIRECT\",\"titleSnapshots\":{}}", null, null, null, Instant.now());
        assertThat(QaOriginCodec.decode(direct).type()).isEqualTo("DIRECT");

        QaSessionEntity missingType = QaSessionEntity.create(UUID.randomUUID(), UUID.randomUUID(),
                "DIRECT", "{\"titleSnapshots\":{}}", null, null, null, Instant.now());
        assertThatThrownBy(() -> QaOriginCodec.decode(missingType))
                .isInstanceOf(IllegalStateException.class);
        QaSessionEntity missingSection = QaSessionEntity.create(UUID.randomUUID(), UUID.randomUUID(),
                "SECTION", "{\"type\":\"SECTION\",\"courseId\":\"" + origin.courseId()
                        + "\",\"titleSnapshots\":{}}", origin.courseId(), origin.sectionId(), null, Instant.now());
        assertThatThrownBy(() -> QaOriginCodec.decode(missingSection))
                .isInstanceOf(IllegalStateException.class);
        QaSessionEntity malformed = QaSessionEntity.create(UUID.randomUUID(), UUID.randomUUID(),
                "DIRECT", "{not-json", null, null, null, Instant.now());
        assertThatThrownBy(() -> QaOriginCodec.decode(malformed)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void displayPagesStopAtTwentyTurnsWhileGenerationKeepsTheFullBranch() {
        Instant now = Instant.now();
        UUID id = UUID.randomUUID();
        QaSessionEntity session = QaSessionEntity.create(id, UUID.randomUUID(), "DIRECT",
                "{\"type\":\"DIRECT\",\"titleSnapshots\":{}}", null, null, null, now);
        QaRepository repo = mock(QaRepository.class);
        QaPorts.ContentReader content = mock(QaPorts.ContentReader.class);
        QaPorts.GenerationOptionsReader options = mock(QaPorts.GenerationOptionsReader.class);
        var policy = QaGenerationOptions.Policy.dashScopeVerified();
        var frozen = QaGenerationOptions.view(QaGenerationOptions.resolve(null, policy));
        when(options.capabilities()).thenReturn(QaGenerationOptions.capabilities(policy));
        Map<UUID, QaPorts.AnswerContent> contents = new java.util.HashMap<>();
        when(content.contentByAnswer(any())).thenReturn(contents);
        Map<UUID, QaViews.GenerationOptionsView> views = new java.util.HashMap<>();
        List<QaSnapshotAssembler.QaPathEntry> chain = new java.util.ArrayList<>();
        for (int turn = 1; turn <= 43; turn++) {
            UUID q = UUID.randomUUID();
            UUID a = UUID.randomUUID();
            var question = QaQuestionVersionEntity.create(q, id, q, 1, session.activeAnswerId, "Q" + turn, now);
            var answer = QaAnswerVersionEntity.create(a, id, q, 1, now);
            answer.state = "COMPLETED";
            chain.addFirst(new QaSnapshotAssembler.QaPathEntry(question, answer));
            when(repo.branch(id, a, 20)).thenReturn(chain.stream().limit(20).toList());
            contents.put(a, new QaPorts.AnswerContent(a, null, "A" + turn));
            views.put(a, frozen);
            session.activeAnswerId = a;
        }
        when(repo.branch(id, session.activeAnswerId, Integer.MAX_VALUE)).thenReturn(chain);
        when(options.readByAnswers(any())).thenReturn(views);
        var assembler = new QaSnapshotAssembler(repo, content, new QaTestDoubles.FakeUsageProjection(),
                new QaTestDoubles.FakeContextMeter(), new QaTestDoubles.FakeAttachments(), options);
        UUID cursor = null;
        for (int first : List.of(24, 4, 1)) {
            var page = assembler.snapshot(session, cursor, session.ownerId);
            assertThat(page.messages()).hasSize(first == 1 ? 6 : 40);
            var question = (QaViews.UserMessageView) page.messages().getFirst();
            assertThat(question.text()).isEqualTo("Q" + first);
            assertThat(page.tailAnswerVersionId()).isEqualTo(cursor == null ? session.activeAnswerId : cursor);
            cursor = question.parentMessageId();
            if (first == 24) {
                verify(repo).branch(id, session.activeAnswerId, 20);
                verify(content).contentByAnswer(org.mockito.ArgumentMatchers.argThat(ids -> ids.size() == 20));
                verify(content, org.mockito.Mockito.never()).readAnswerContent(any());
                var previous = chain.subList(1, chain.size()).reversed();
                var appended = assembler.afterAsk(session, session.ownerId, previous,
                        List.of(), chain.getFirst(), List.of());
                assertThat(appended).isEqualTo(page);
                verify(repo).branch(id, session.activeAnswerId, 20);
                verify(repo).attachments(any());
            }
        }
        assertThat(cursor).isNull();
        assertThat(assembler.pathEntries(session, session.activeAnswerId, true)).hasSize(43);
        assertThatThrownBy(() -> assembler.snapshot(session, UUID.randomUUID(), session.ownerId))
                .isInstanceOfSatisfying(QaFailure.class, failure -> assertThat(failure.status()).isEqualTo(404));
    }

    @Test
    void queuedAnswerSnapshotRequiresRealProjectionsAndAllowsEmptyOutput() {
        UUID sessionId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID questionId = UUID.randomUUID();
        UUID answerId = UUID.randomUUID();
        Instant now = Instant.now();
        QaSessionEntity session = QaSessionEntity.create(sessionId, ownerId, "DIRECT",
                "{\"type\":\"DIRECT\",\"titleSnapshots\":{}}", null, null, null, now);
        session.activeAnswerId = answerId;
        QaQuestionVersionEntity question = QaQuestionVersionEntity.create(questionId, sessionId,
                questionId, 1, null, "Question", now);
        QaAnswerVersionEntity answer = QaAnswerVersionEntity.create(answerId, sessionId, questionId, 1, now);
        QaRepository repo = mock(QaRepository.class);
        when(repo.branch(sessionId, answerId, 20))
                .thenReturn(List.of(new QaSnapshotAssembler.QaPathEntry(question, answer)));
        QaPorts.ContentReader content = mock(QaPorts.ContentReader.class);
        QaPorts.GenerationOptionsReader options = mock(QaPorts.GenerationOptionsReader.class);
        var policy = QaGenerationOptions.Policy.dashScopeVerified();
        var frozen = QaGenerationOptions.view(QaGenerationOptions.resolve(null, policy));
        when(content.contentByAnswer(List.of(answerId)))
                .thenReturn(Map.of(answerId, new QaPorts.AnswerContent(answerId, null, "")));
        when(options.readByAnswers(List.of(answerId))).thenReturn(Map.of(answerId, frozen));
        when(options.capabilities()).thenReturn(QaGenerationOptions.capabilities(policy));
        var assembler = new QaSnapshotAssembler(repo, content, new QaTestDoubles.FakeUsageProjection(),
                new QaTestDoubles.FakeContextMeter(), new QaTestDoubles.FakeAttachments(), options);

        QaViews.SessionSnapshot snapshot = assembler.snapshot(session, null, ownerId);
        assertThat(snapshot.generationOptionsCapabilities()).isEqualTo(QaGenerationOptions.capabilities(policy));
        assertThat(snapshot.sourceSummaries()).isEmpty();
        var assistant = (QaViews.AssistantMessageView) snapshot.messages().getLast();
        assertThat(assistant.content()).isEmpty();
        assertThat(assistant.thinking()).isNull();
        assertThat(assistant.generationOptions()).isEqualTo(frozen);

        when(options.readByAnswers(List.of(answerId))).thenReturn(Map.of());
        assertThatThrownBy(() -> assembler.snapshot(session, null, ownerId))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
        when(options.readByAnswers(List.of(answerId))).thenReturn(Map.of(answerId, frozen));
        when(content.contentByAnswer(List.of(answerId))).thenReturn(Map.of());
        assertThatThrownBy(() -> assembler.snapshot(session, null, ownerId))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.code()).isEqualTo("DEPENDENCY_UNAVAILABLE"));
    }

    @Test
    void activityOutboxFailsClosedWithoutDependenciesAndUsesTheProvidedRoute() {
        QaPorts.QuestionActivity activity = new QaPorts.QuestionActivity(UUID.randomUUID(), UUID.randomUUID(), "STUDENT", true, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), null, null, null, Instant.now());
        assertThatThrownBy(() -> new QaActivityOutbox((OutboxStore) null, (RuntimeStateStore) null, (QaPorts.ActivityRouter) null).publish(activity))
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
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.FENCED, UUID.randomUUID(), "v1")));
        assertThatThrownBy(() -> new QaActivityOutbox(outbox, runtime, router).publish(activity))
                .isInstanceOfSatisfying(QaFailure.class,
                        failure -> assertThat(failure.status()).isEqualTo(503));

        UUID epoch = UUID.randomUUID();
        when(runtime.current()).thenReturn(Optional.of(new AsyncRuntimeState(AsyncRuntimeState.GateState.OPEN, epoch, "v1")));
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
        QaViews.SessionSnapshot snapshot = new QaViews.SessionSnapshot(UUID.randomUUID(), new QaViews.OriginView("DIRECT", null, null, null, new QaViews.TitleSnapshots(null, null, null)), "1", "1", null, null, Instant.now(), "X", java.util.List.of(), java.util.List.of(), QaViews.ContextUsage.unavailable(), java.util.List.of(), null, null, null);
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
