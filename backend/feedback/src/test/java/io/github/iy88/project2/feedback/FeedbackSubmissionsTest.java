package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataIntegrityViolationException;

class FeedbackSubmissionsTest {
    private static final UUID ACTOR = UUID.randomUUID();
    private static final UUID MAINTAINER = UUID.randomUUID();
    private static final UUID COURSE = UUID.randomUUID();
    private static final UUID CONTENT = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final String DESCRIPTION = "本节示例与课程表述不一致";
    private static final String IDEMPOTENCY_KEY = "submit-key-1";
    private static final FeedbackPorts.Target TARGET = new FeedbackPorts.Target(FeedbackPorts.TargetType.SECTION,
            SECTION, COURSE, CONTENT);

    private final FeedbackRepository feedbacks = mock(FeedbackRepository.class);
    private final FeedbackActors actors = mock(FeedbackActors.class);
    private final FeedbackPorts.TargetEvidence evidence = mock(FeedbackPorts.TargetEvidence.class);
    private final NotificationRegistration registration = mock(NotificationRegistration.class);
    private final ActiveAdministratorReader administrators = mock(ActiveAdministratorReader.class);
    private FeedbackSubmissions submissions;

    @BeforeEach
    void setUp() {
        var targets = new FeedbackTargets(evidence, actors);
        submissions = new FeedbackSubmissions(new FeedbackSubmissionStore(feedbacks),
                new FeedbackSubmissionWriter(feedbacks, targets, registration, administrators, Optional.empty()),
                targets);
        when(actors.find(any())).thenReturn(Optional.empty());
        when(actors.find(MAINTAINER)).thenReturn(Optional.of(
                new FeedbackActors.Actor(MAINTAINER, "李老师", "teacher", "li@example.test")));
    }

    @Test
    void qaRequiresAnOwnerAndNeverFallsBackToCourseEvidence() {
        var request = new FeedbackCommands.SubmitFeedback("answer", CONTENT, "answer_error", DESCRIPTION,
                null, null, List.of());
        assertThatThrownBy(() -> submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, request))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> assertThat(failure.status()).isEqualTo(503));
        var forged = new FeedbackCommands.SubmitFeedback("citation", CONTENT, "citation_issue", DESCRIPTION,
                null, null, List.of(new FeedbackCommands.RelatedMaterial(COURSE, CONTENT)));
        assertThatThrownBy(() -> submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, forged))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> assertThat(failure.status()).isEqualTo(422));
        verifyNoInteractions(evidence, registration);
        verify(feedbacks, never()).add(any());
    }

    @Test
    void assignsTheFirstCurrentMaintainerAndRecordsTheSubmission() {
        when(evidence.resolve(any(), any(), any())).thenReturn(evidence(List.of(MAINTAINER)));

        var result = submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, sectionFeedback());

        assertThat(result.stage()).isEqualTo("pending");
        assertThat(result.revision()).isEqualTo(1);
        assertThat(result.duplicate()).isFalse();
        assertThat(result.transferReason()).isNull();
        assertThat(result.assignee()).isEqualTo(new FeedbackViews.FeedbackAssignee(MAINTAINER, "李老师", "teacher"));

        var captured = ArgumentCaptor.forClass(FeedbackEntity.class);
        verify(feedbacks).add(captured.capture());
        FeedbackEntity stored = captured.getValue();
        assertThat(stored.submitterId()).isEqualTo(ACTOR);
        assertThat(stored.type()).isEqualTo(FeedbackType.SECTION_CONTENT);
        assertThat(stored.assigneeId()).isEqualTo(MAINTAINER);
        assertThat(stored.stage()).isEqualTo(FeedbackStage.PENDING);
        verify(feedbacks).addEvent(any());
        verify(feedbacks).addRelatedMaterials(any(), any());
    }

    @Test
    void fallsBackToTheAdministratorPoolWhenNoMaintainerIsEligible() {
        when(evidence.resolve(any(), any(), any())).thenReturn(evidence(List.of()));

        var result = submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, sectionFeedback());

        assertThat(result.assignee()).isNull();
        assertThat(result.transferReason()).isEqualTo("NO_ELIGIBLE_MAINTAINER");
        assertThat(result.stage()).isEqualTo("pending");
    }

    @Test
    void materialFeedbackKeepsTheExactVersionEvidenceAndAdminFallback() {
        UUID materialId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        FeedbackPorts.Target materialTarget = new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL,
                versionId, null, null);
        var related = List.of(new FeedbackPorts.RelatedMaterial(materialId, versionId));
        when(evidence.resolve(any(), any(), any())).thenReturn(
                new FeedbackPorts.Evidence(materialTarget, "资料", UUID.randomUUID(), related, List.of()));

        var result = submissions.submit(ACTOR, AccessLevel.STUDENT, "material-key-1",
                new FeedbackCommands.SubmitFeedback("material", versionId, "material_content", "资料内容有误", null, null,
                        List.of()));

        assertThat(result.assignee()).isNull();
        assertThat(result.transferReason()).isEqualTo("NO_ELIGIBLE_MAINTAINER");
        var feedback = ArgumentCaptor.forClass(FeedbackEntity.class);
        verify(feedbacks).add(feedback.capture());
        verify(feedbacks).addRelatedMaterials(feedback.getValue().id(),
                List.of(new FeedbackViews.FeedbackRelatedMaterial(materialId, versionId)));
        verify(feedbacks).addEvent(any());
    }

    @Test
    void replaysTheStoredReceiptForTheSameIdempotencyKeyAndPayload() {
        String payloadHash = new FeedbackTargets(evidence, actors).payloadHash(
                FeedbackType.SECTION_CONTENT, SECTION, DESCRIPTION, COURSE, CONTENT, List.of(), null);
        var stored = FeedbackEntity.create(UUID.randomUUID(),
                new SubmissionDetails(ACTOR, TARGET, "第一节", null, FeedbackType.SECTION_CONTENT, DESCRIPTION,
                        Instant.now()),
                new FeedbackViews.FeedbackAssignee(MAINTAINER, "李老师", "teacher"), null, FeedbackDigests.sha256("v1"),
                IDEMPOTENCY_KEY, payloadHash);
        when(feedbacks.findSubmission(ACTOR, IDEMPOTENCY_KEY)).thenReturn(Optional.of(stored));

        var result = submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, sectionFeedback());

        assertThat(result.feedbackId()).isEqualTo(stored.id());
        assertThat(result.duplicate()).isFalse();
        assertThat(result.stage()).isEqualTo("pending");
        assertThat(result.revision()).isEqualTo(1);
        verify(feedbacks, never()).add(any());
        verifyNoInteractions(evidence);
    }

    @Test
    void rejectsAReusedIdempotencyKeyForDifferentContent() {
        var stored = FeedbackEntity.create(UUID.randomUUID(),
                new SubmissionDetails(ACTOR, TARGET, "第一节", null, FeedbackType.SECTION_CONTENT, "另一段描述",
                        Instant.now()),
                null, "NO_ELIGIBLE_MAINTAINER", FeedbackDigests.sha256("v1"), IDEMPOTENCY_KEY,
                FeedbackDigests.sha256("another-payload"));
        when(feedbacks.findSubmission(ACTOR, IDEMPOTENCY_KEY)).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, sectionFeedback()))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
                });
    }

    @Test
    void returnsTheCommittedWinnerWhenTheWriterFindsTheSameSubmission() {
        var targets = new FeedbackTargets(evidence, actors);
        var resolved = evidence(List.of(MAINTAINER));
        when(evidence.resolve(any(), any(), any())).thenReturn(resolved);
        String payloadHash = targets.payloadHash(FeedbackType.SECTION_CONTENT, SECTION, DESCRIPTION, COURSE, CONTENT,
                List.of(), null);
        String fingerprint = targets.evidenceFingerprint(FeedbackType.SECTION_CONTENT, resolved, List.of());
        var stored = storedSubmission(IDEMPOTENCY_KEY, payloadHash, fingerprint);
        when(feedbacks.findSubmission(ACTOR, IDEMPOTENCY_KEY)).thenReturn(Optional.empty());
        when(feedbacks.findByBusinessKey(ACTOR, fingerprint, FeedbackType.SECTION_CONTENT))
                .thenReturn(Optional.of(stored));

        var result = submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, sectionFeedback());

        assertThat(result.feedbackId()).isEqualTo(stored.id());
        assertThat(result.stage()).isEqualTo("pending");
        assertThat(result.revision()).isEqualTo(1);
        assertThat(result.assignee().id()).isEqualTo(MAINTAINER);
        verify(feedbacks, never()).add(any());
    }

    @Test
    void rejectsAReusedIdempotencyKeyWhenTheWriterFindsAnotherPayload() {
        var targets = new FeedbackTargets(evidence, actors);
        var resolved = evidence(List.of(MAINTAINER));
        when(evidence.resolve(any(), any(), any())).thenReturn(resolved);
        String fingerprint = targets.evidenceFingerprint(FeedbackType.SECTION_CONTENT, resolved, List.of());
        var stored = storedSubmission(IDEMPOTENCY_KEY, FeedbackDigests.sha256("another-payload"), fingerprint);
        when(feedbacks.findSubmission(ACTOR, IDEMPOTENCY_KEY)).thenReturn(Optional.empty());
        when(feedbacks.findByBusinessKey(ACTOR, fingerprint, FeedbackType.SECTION_CONTENT))
                .thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, sectionFeedback()))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("IDEMPOTENCY_KEY_REUSED");
                    assertThat(failure.details().get("existingFeedbackId")).isEqualTo(stored.id());
                });
        verify(feedbacks, never()).add(any());
    }

    @Test
    void reportsTheCommittedBusinessConflictWhenTheWriterFindsAnotherKey() {
        var targets = new FeedbackTargets(evidence, actors);
        var resolved = evidence(List.of(MAINTAINER));
        when(evidence.resolve(any(), any(), any())).thenReturn(resolved);
        String payloadHash = targets.payloadHash(FeedbackType.SECTION_CONTENT, SECTION, DESCRIPTION, COURSE, CONTENT,
                List.of(), null);
        String fingerprint = targets.evidenceFingerprint(FeedbackType.SECTION_CONTENT, resolved, List.of());
        var stored = storedSubmission("earlier-key-1", payloadHash, fingerprint);
        when(feedbacks.findSubmission(ACTOR, IDEMPOTENCY_KEY)).thenReturn(Optional.empty());
        when(feedbacks.findByBusinessKey(ACTOR, fingerprint, FeedbackType.SECTION_CONTENT))
                .thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, sectionFeedback()))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("FEEDBACK_ALREADY_SUBMITTED");
                    assertThat(failure.details().get("existingFeedbackId")).isEqualTo(stored.id());
                    assertThat(failure.details().get("existingStage")).isEqualTo("pending");
                });
        verify(feedbacks, never()).add(any());
    }

    @Test
    void recoversTheCommittedWinnerAfterAUniqueViolation() {
        var targets = new FeedbackTargets(evidence, actors);
        var resolved = evidence(List.of(MAINTAINER));
        when(evidence.resolve(any(), any(), any())).thenReturn(resolved);
        String payloadHash = targets.payloadHash(FeedbackType.SECTION_CONTENT, SECTION, DESCRIPTION, COURSE, CONTENT,
                List.of(), null);
        String fingerprint = targets.evidenceFingerprint(FeedbackType.SECTION_CONTENT, resolved, List.of());
        var stored = storedSubmission(IDEMPOTENCY_KEY, payloadHash, fingerprint);
        when(feedbacks.findSubmission(ACTOR, IDEMPOTENCY_KEY)).thenReturn(Optional.empty(), Optional.of(stored));
        when(feedbacks.findByBusinessKey(ACTOR, fingerprint, FeedbackType.SECTION_CONTENT))
                .thenReturn(Optional.empty());
        doThrow(new DataIntegrityViolationException("duplicate")).when(feedbacks).add(any());

        var result = submissions.submit(ACTOR, AccessLevel.STUDENT, IDEMPOTENCY_KEY, sectionFeedback());

        assertThat(result.feedbackId()).isEqualTo(stored.id());
        assertThat(result.stage()).isEqualTo("pending");
        verify(feedbacks).add(any());
    }

    private static FeedbackEntity storedSubmission(String idempotencyKey, String payloadHash, String fingerprint) {
        return FeedbackEntity.create(UUID.randomUUID(),
                new SubmissionDetails(ACTOR, TARGET, "第一节 示例", null, FeedbackType.SECTION_CONTENT, DESCRIPTION,
                        Instant.now()),
                new FeedbackViews.FeedbackAssignee(MAINTAINER, "李老师", "teacher"), null, fingerprint,
                idempotencyKey, payloadHash);
    }

    private static FeedbackPorts.Evidence evidence(List<UUID> maintainers) {
        return new FeedbackPorts.Evidence(TARGET, "第一节 示例", null, List.of(), maintainers);
    }

    private static FeedbackCommands.SubmitFeedback sectionFeedback() {
        return new FeedbackCommands.SubmitFeedback("section", SECTION, "section_content", DESCRIPTION, CONTENT,
                COURSE, List.of());
    }

}
