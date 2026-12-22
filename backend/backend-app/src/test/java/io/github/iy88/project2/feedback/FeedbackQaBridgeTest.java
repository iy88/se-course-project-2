package io.github.iy88.project2.feedback;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.iy88.project2.feedback.bridge.FeedbackQaBridgeConfiguration;
import io.github.iy88.project2.qa.QaFeedbackService;
import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

class FeedbackQaBridgeTest {
    private static final UUID FEEDBACK = UUID.randomUUID();
    private static final UUID QUESTION = UUID.randomUUID();
    private static final UUID ANSWER = UUID.randomUUID();
    private static final UUID CITATION = UUID.randomUUID();
    private static final UUID OTHER_CITATION = UUID.randomUUID();
    private static final UUID MATERIAL = UUID.randomUUID();
    private static final UUID VERSION = UUID.randomUUID();
    private static final UUID FILE = UUID.randomUUID();

    @Test
    void wiresProductionBridgeBeansAndDelegatesAuthorizationToTheFeedbackScope() {
        QaEvidenceScope scope = mock(QaEvidenceScope.class);
        QaPorts.FeedbackEvidencePort port = mock(QaPorts.FeedbackEvidencePort.class);
        UUID viewer = UUID.randomUUID();
        when(scope.canReadEvidence(FEEDBACK, viewer)).thenReturn(true);
        try (var context = context(scope, port)) {
            var authorizer = context.getBean(QaPorts.FeedbackAuthorizer.class);
            assertThat(authorizer.canReadEvidence(FEEDBACK, viewer)).isTrue();
            assertThat(authorizer.canReadEvidence(FEEDBACK, UUID.randomUUID())).isFalse();
            verify(scope).canReadEvidence(FEEDBACK, viewer);
            assertThat(context.getBean(QaFeedbackEvidence.class)).isNotNull();
            assertThat(context.getBean(QaPorts.FeedbackEvidencePort.class)).isSameAs(port);
        }
    }

    @Test
    void injectsTheProductionQaFeedbackServiceAsTheBridgeEvidencePort() throws Exception {
        QaEvidenceScope scope = mock(QaEvidenceScope.class);
        UUID viewer = UUID.randomUUID();
        when(scope.canReadEvidence(FEEDBACK, viewer)).thenReturn(true);
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(EntityManager.class, () -> mock(EntityManager.class));
            context.registerBean(QaEvidenceScope.class, () -> scope);
            context.register(Class.forName("io.github.iy88.project2.qa.QaRepository"),
                    QaFeedbackService.class, FeedbackQaBridgeConfiguration.class);
            context.refresh();
            var port = context.getBean(QaPorts.FeedbackEvidencePort.class);
            assertThat(port).isInstanceOf(QaFeedbackService.class);
            assertThat(context.getBean(QaFeedbackEvidence.class)).isNotNull().isNotSameAs(port);
            var authorizer = context.getBean(QaPorts.FeedbackAuthorizer.class);
            assertThat(authorizer.canReadEvidence(FEEDBACK, viewer)).isTrue();
            verify(scope).canReadEvidence(FEEDBACK, viewer);
        }
    }

    @Test
    void bindsThroughTheCallerTransactionAndConvertsTheCollectionTypes() {
        QaEvidenceScope scope = mock(QaEvidenceScope.class);
        QaPorts.FeedbackEvidencePort port = mock(QaPorts.FeedbackEvidencePort.class);
        UUID actor = UUID.randomUUID();
        when(port.bindInTx(FEEDBACK, actor, "citation", CITATION)).thenReturn(
                new QaPorts.EvidenceBinding("fingerprint", QUESTION, ANSWER,
                        List.of(OTHER_CITATION, CITATION), List.of(MATERIAL)));
        try (var context = context(scope, port)) {
            var binding = context.getBean(QaFeedbackEvidence.class)
                    .bindInTx(FEEDBACK, actor, "citation", CITATION);
            assertThat(binding.fingerprint()).isEqualTo("fingerprint");
            assertThat(binding.questionVersionId()).isEqualTo(QUESTION);
            assertThat(binding.answerVersionId()).isEqualTo(ANSWER);
            assertThat(binding.citationIds()).containsExactlyInAnyOrder(CITATION, OTHER_CITATION);
            assertThat(binding.relatedMaterialIds()).containsExactly(MATERIAL);
        }
    }

    @Test
    void translatesQaBusinessRejectionsWithoutTurningThemIntoUnavailable() {
        QaEvidenceScope scope = mock(QaEvidenceScope.class);
        QaPorts.FeedbackEvidencePort port = mock(QaPorts.FeedbackEvidencePort.class);
        UUID actor = UUID.randomUUID();
        try (var context = context(scope, port)) {
            var bridge = context.getBean(QaFeedbackEvidence.class);
            assertMapped(bridge, port, actor, new QaFailure(422, "QA_TARGET_NOT_FEEDBACKABLE", "not feedbackable"),
                    422, "FB-4401");
            assertMapped(bridge, port, actor, new QaFailure(404, "QA_NOT_FOUND", "missing"), 404, "FB-4404");
            assertMapped(bridge, port, actor, QaFailure.sessionDeleted(), 409, "FB-4412");
            assertMapped(bridge, port, actor, new QaFailure(409, "SESSION_ARCHIVED", "archived"), 409,
                    "SESSION_ARCHIVED");
            assertMapped(bridge, port, actor, QaFailure.unavailable(), 503, "FB-4503");
            assertMapped(bridge, port, actor, new IllegalStateException("dependency failed"), 503, "FB-4503");
            assertMapped(bridge, port, actor, new FeedbackFailure(409, "FB-4409", "duplicate"), 409, "FB-4409");
        }
    }

    @Test
    void projectsOnlyTheMinimalAuthorizedEvidenceAndRejectsUnauthorizedReads() {
        QaEvidenceScope scope = mock(QaEvidenceScope.class);
        QaPorts.FeedbackEvidencePort port = mock(QaPorts.FeedbackEvidencePort.class);
        UUID viewer = UUID.randomUUID();
        var citation = new QaViews.CitationView(CITATION, ANSWER, MATERIAL, VERSION, FILE,
                "数字信号处理讲义", "dsp-notes-v2.pdf", "信号与系统",
                List.of(new QaViews.LocatorView("PAGE/p=3", null, null)), "AVAILABLE", 3);
        when(port.readFeedbackEvidence(FEEDBACK, viewer)).thenReturn(new QaViews.ReadOnlyEvidence(
                true, 1, QUESTION, ANSWER, List.of(CITATION), "解释低通滤波", "频谱分解见课程讲义。",
                List.of(citation)));
        when(port.readFeedbackEvidence(FEEDBACK, null)).thenReturn(new QaViews.ReadOnlyEvidence(
                false, 0, null, null, List.of(), null, null, List.of()));
        try (var context = context(scope, port)) {
            var bridge = context.getBean(QaFeedbackEvidence.class);
            var evidence = bridge.readFeedbackEvidence(FEEDBACK, viewer);
            assertThat(evidence.feedbackId()).isEqualTo(FEEDBACK);
            assertThat(evidence.questionVersionId()).isEqualTo(QUESTION);
            assertThat(evidence.text()).isEqualTo("解释低通滤波");
            assertThat(evidence.answerVersionId()).isEqualTo(ANSWER);
            assertThat(evidence.parts()).singleElement().satisfies(part -> {
                assertThat(part.markdown()).isEqualTo("频谱分解见课程讲义。");
                assertThat(part.citationIds()).containsExactly(CITATION);
            });
            assertThat(evidence.citations()).singleElement().satisfies(citationEvidence -> {
                assertThat(citationEvidence.citationId()).isEqualTo(CITATION);
                assertThat(citationEvidence.materialId()).isEqualTo(MATERIAL);
                assertThat(citationEvidence.materialVersionId()).isEqualTo(VERSION);
                assertThat(citationEvidence.materialFileId()).isEqualTo(FILE);
                assertThat(citationEvidence.titleSnapshot()).isEqualTo("数字信号处理讲义");
                assertThat(citationEvidence.locators()).singleElement().satisfies(locator -> {
                    assertThat(locator.unitRef()).isEqualTo("PAGE/p=3");
                    assertThat(locator.start()).isNull();
                    assertThat(locator.end()).isNull();
                });
            });

            assertThatThrownBy(() -> bridge.readFeedbackEvidence(FEEDBACK, null))
                    .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                        assertThat(failure.status()).isEqualTo(403);
                        assertThat(failure.code()).isEqualTo("FB-4403");
                    });
        }
    }

    @Test
    void restrictsSerializedEvidenceJsonToTheMinimalFields() throws Exception {
        QaEvidenceScope scope = mock(QaEvidenceScope.class);
        QaPorts.FeedbackEvidencePort port = mock(QaPorts.FeedbackEvidencePort.class);
        UUID viewer = UUID.randomUUID();
        var citation = new QaViews.CitationView(CITATION, ANSWER, MATERIAL, VERSION, FILE,
                "数字信号处理讲义", "dsp-notes-v2.pdf", "信号与系统",
                List.of(new QaViews.LocatorView("PAGE/p=3", null, null)), "AVAILABLE", 3);
        var projection = new QaViews.ReadOnlyEvidence(true, 1, QUESTION, ANSWER,
                List.of(CITATION), "解释低通滤波", "频谱分解见课程讲义。", List.of(citation));
        when(port.readFeedbackEvidence(FEEDBACK, viewer)).thenReturn(projection);
        try (var context = context(scope, port)) {
            var evidence = context.getBean(QaFeedbackEvidence.class)
                    .readFeedbackEvidence(FEEDBACK, viewer);
            var mapper = new ObjectMapper().findAndRegisterModules();
            String projectionJson = mapper.writeValueAsString(projection);
            String evidenceJson = mapper.writeValueAsString(evidence);
            for (String json : List.of(projectionJson, evidenceJson)) {
                assertThat(json).doesNotContain("thinking", "planning", "attachments",
                        "objectKey", "putUrl", "sources", "sessionId", "内部思考",
                        "先核对定义");
            }
            assertThat(projectionJson).contains("解释低通滤波", "频谱分解见课程讲义。");
            assertThat(evidenceJson).contains("解释低通滤波", "频谱分解见课程讲义。");
        }
    }

    private static void assertMapped(QaFeedbackEvidence bridge, QaPorts.FeedbackEvidencePort port, UUID actor,
            RuntimeException failure, int status, String code) {
        doThrow(failure).when(port).bindInTx(any(), any(), any(), any());
        assertThatThrownBy(() -> bridge.bindInTx(FEEDBACK, actor, "answer", ANSWER))
                .isInstanceOfSatisfying(FeedbackFailure.class, mapped -> {
                    assertThat(mapped.status()).isEqualTo(status);
                    assertThat(mapped.code()).isEqualTo(code);
                });
    }

    private static AnnotationConfigApplicationContext context(QaEvidenceScope scope, QaPorts.FeedbackEvidencePort port) {
        var context = new AnnotationConfigApplicationContext();
        context.registerBean(QaEvidenceScope.class, () -> scope);
        context.registerBean(QaPorts.FeedbackEvidencePort.class, () -> port);
        context.register(FeedbackQaBridgeConfiguration.class);
        context.refresh();
        return context;
    }
}
