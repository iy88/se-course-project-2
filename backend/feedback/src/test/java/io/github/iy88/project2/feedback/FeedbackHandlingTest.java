package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.notification.ActiveAdministratorReader;
import io.github.iy88.project2.notification.NotificationRegistration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class FeedbackHandlingTest {
    private static final UUID SUBMITTER = UUID.randomUUID();
    private static final UUID MAINTAINER = UUID.randomUUID();
    private static final UUID COURSE = UUID.randomUUID();
    private static final UUID CONTENT = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final FeedbackPorts.Target TARGET = new FeedbackPorts.Target(FeedbackPorts.TargetType.SECTION,
            SECTION, COURSE, CONTENT);

    private final FeedbackRepository feedbacks = mock(FeedbackRepository.class);
    private final FeedbackActors actors = mock(FeedbackActors.class);
    private final FeedbackPorts.TargetEvidence targetEvidence = mock(FeedbackPorts.TargetEvidence.class);
    private final NotificationRegistration registration = mock(NotificationRegistration.class);
    private final ActiveAdministratorReader administrators = mock(ActiveAdministratorReader.class);
    private final FeedbackEligibility eligibility = mock(FeedbackEligibility.class);
    private final FeedbackHandling handling = new FeedbackHandling(feedbacks,
            new FeedbackTargets(targetEvidence, actors), registration, administrators, eligibility);
    private FeedbackEntity feedback;

    @BeforeEach
    void setUp() {
        when(eligibility.eligibleHandler(any())).thenReturn(true);
        when(actors.find(any())).thenReturn(Optional.empty());
        when(actors.find(MAINTAINER)).thenReturn(Optional.of(
                new FeedbackActors.Actor(MAINTAINER, "李老师", "teacher", "li@example.test")));
        feedback = FeedbackEntity.create(UUID.randomUUID(),
                new SubmissionDetails(SUBMITTER, TARGET, "第一节", null, FeedbackType.SECTION_CONTENT,
                        "本节示例与课程表述不一致", Instant.now()),
                new FeedbackViews.FeedbackAssignee(MAINTAINER, "李老师", "teacher"), null,
                FeedbackDigests.sha256("v1"), "submit-key-1", FeedbackDigests.sha256("payload"));
        when(feedbacks.findForUpdate(feedback.id())).thenReturn(Optional.of(feedback));
        when(feedbacks.relatedMaterials(feedback.id())).thenReturn(List.of());
        when(feedbacks.openTransferRequests(feedback.id())).thenReturn(List.of());
    }

    @Test
    void candidatesAreAdminOnlyAndReassignmentRechecksMembershipAndQualification() {
        var admin = UUID.randomUUID();
        var unrelated = UUID.randomUUID();
        when(feedbacks.find(feedback.id())).thenReturn(Optional.of(feedback));
        when(actors.find(unrelated)).thenReturn(Optional.of(
                new FeedbackActors.Actor(unrelated, "李老师", "teacher", "other@example.test")));
        when(targetEvidence.resolve(any(), any(), any())).thenReturn(
                new FeedbackPorts.Evidence(TARGET, "第一节", null, List.of(), List.of(MAINTAINER)));
        assertThatThrownBy(() -> handling.assignmentCandidates(MAINTAINER, AccessLevel.TEACHER, feedback.id()))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> assertThat(failure.status()).isEqualTo(403));
        assertThat(handling.assignmentCandidates(admin, AccessLevel.ADMIN, feedback.id()))
                .containsExactly(new FeedbackViews.AssignmentCandidate(MAINTAINER, "李老师", "li@example.test"));
        var command = new FeedbackCommands.Assignment("reassign", "更新", 1L, MAINTAINER);
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(false);
        assertThat(handling.assignmentCandidates(admin, AccessLevel.ADMIN, feedback.id())).isEmpty();
        assertThatThrownBy(() -> handling.assign(admin, AccessLevel.ADMIN, feedback.id(), command))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> assertThat(failure.status()).isEqualTo(409));
        when(eligibility.eligibleHandler(MAINTAINER)).thenReturn(true);
        when(targetEvidence.resolve(any(), any(), any())).thenReturn(
                new FeedbackPorts.Evidence(TARGET, "第一节", null, List.of(), List.of()));
        assertThatThrownBy(() -> handling.assign(admin, AccessLevel.ADMIN, feedback.id(), command))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure ->
                        assertThat(failure.code()).isEqualTo("FEEDBACK_ASSIGNEE_INELIGIBLE"));
        assertThat(feedback.revision()).isEqualTo(1);
    }

    @Test
    void rejectsAStaleRevisionWhenRecordingAConclusion() {
        feedback.accept(Instant.now());

        assertThatThrownBy(() -> handling.conclude(MAINTAINER, AccessLevel.TEACHER, feedback.id(),
                new FeedbackCommands.Conclusion("已更正", "按课程大纲", true, 1L)))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(409);
                    assertThat(failure.code()).isEqualTo("FB-4413");
                });
        assertThat(feedback.stage()).isEqualTo(FeedbackStage.IN_PROGRESS);
    }

    @Test
    void recordsTheConclusionAndMovesTheFeedbackToReplied() {
        feedback.accept(Instant.now());

        var result = handling.conclude(MAINTAINER, AccessLevel.TEACHER, feedback.id(),
                new FeedbackCommands.Conclusion("已更正", "按课程大纲", true, 2L));

        assertThat(result.stage()).isEqualTo("replied");
        assertThat(result.conclusion().result()).isEqualTo("已更正");
        assertThat(result.conclusion().basis()).isEqualTo("按课程大纲");
        assertThat(result.conclusion().needRevision()).isTrue();
        assertThat(result.handler().id()).isEqualTo(MAINTAINER);
        assertThat(feedback.revision()).isEqualTo(3);
        assertThat(feedback.stage()).isEqualTo(FeedbackStage.REPLIED);
        verify(feedbacks).addEvent(any());
    }

    @Test
    void reopeningADisputeCountsEachDisputeAndReturnsTheFeedbackToProcessing() {
        feedback.accept(Instant.now());
        handling.conclude(MAINTAINER, AccessLevel.TEACHER, feedback.id(),
                new FeedbackCommands.Conclusion("已更正", "按课程大纲", false, 2L));
        when(feedbacks.disputeCount(feedback.id())).thenReturn(1L);

        var result = handling.dispute(SUBMITTER, AccessLevel.STUDENT, feedback.id(),
                new FeedbackCommands.Dispute("结论没有说明依据"));

        assertThat(result.stage()).isEqualTo("in_progress");
        assertThat(result.assignee()).isNull();
        assertThat(result.disputeCount()).isEqualTo(1);
        assertThat(feedback.revision()).isEqualTo(4);
        var captured = ArgumentCaptor.forClass(FeedbackEventEntity.class);
        verify(feedbacks, atLeastOnce()).addEvent(captured.capture());
        var dispute = captured.getAllValues().stream()
                .filter(event -> event.kind() == FeedbackEventEntity.Kind.DISPUTED).findFirst();
        assertThat(dispute).isPresent();
        assertThat(dispute.get().eventNote()).isEqualTo("结论没有说明依据");
    }

}
