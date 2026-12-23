package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;
import io.github.iy88.project2.core.security.access.AccessLevel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class FeedbackQueriesTest {
    private static final UUID SUBMITTER = UUID.randomUUID();
    private static final UUID MAINTAINER = UUID.randomUUID();
    private static final UUID STRANGER = UUID.randomUUID();
    private static final UUID COURSE = UUID.randomUUID();
    private static final UUID CONTENT = UUID.randomUUID();
    private static final UUID SECTION = UUID.randomUUID();
    private static final FeedbackPorts.Target TARGET = new FeedbackPorts.Target(FeedbackPorts.TargetType.SECTION,
            SECTION, COURSE, CONTENT);

    private final FeedbackRepository feedbacks = mock(FeedbackRepository.class);
    private final FeedbackPorts.MaterialRevisions revisions = mock(FeedbackPorts.MaterialRevisions.class);
    private final QaEvidenceScope scope = new QaEvidenceScope(feedbacks, () -> java.util.Set.of(MAINTAINER));
    private final FeedbackQueries queries = new FeedbackQueries(feedbacks, revisions, Optional.empty(), scope,
            (target, materials) -> new FeedbackPorts.TargetDescription(List.of("物理", "测量"), List.of()));
    private FeedbackEntity feedback;

    @BeforeEach
    void setUp() {
        feedback = FeedbackEntity.create(UUID.randomUUID(),
                new SubmissionDetails(SUBMITTER, TARGET, "第一节", null, FeedbackType.SECTION_CONTENT,
                        "本节示例与课程表述不一致", Instant.now()),
                new FeedbackViews.FeedbackAssignee(MAINTAINER, "李老师", "teacher"), null,
                FeedbackDigests.sha256("v1"), "submit-key-1", FeedbackDigests.sha256("payload"));
        when(feedbacks.find(feedback.id())).thenReturn(Optional.of(feedback));
        when(feedbacks.relatedMaterials(feedback.id())).thenReturn(List.of());
        when(feedbacks.events(feedback.id())).thenReturn(List.of());
    }

    @Test
    void qaEvidenceRequiresAnExistingQaBindingEvenForAnAssignedAdministrator() {
        assertThat(scope.canReadEvidence(feedback.id(), MAINTAINER)).isFalse();
        assertThat(scope.canReadEvidence(UUID.randomUUID(), MAINTAINER)).isFalse();
        assertThat(scope.canReadEvidence(null, MAINTAINER)).isFalse();
        assertThat(scope.canReadEvidence(feedback.id(), null)).isFalse();
    }

    @Test
    void hidesFeedbackFromAnAccountWithoutAViewingRole() {
        assertThatThrownBy(() -> queries.detail(STRANGER, AccessLevel.STUDENT, feedback.id()))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(404);
                    assertThat(failure.code()).isEqualTo("FB-4404");
                });
    }

    @Test
    void showsTheSubmitterViewAndReadsMaterialRevisionsFromTheRequiredPort() {
        var material = UUID.randomUUID();
        var version = UUID.randomUUID();
        when(feedbacks.relatedMaterials(feedback.id()))
                .thenReturn(List.of(new FeedbackViews.FeedbackRelatedMaterial(material, version)));
        when(revisions.studentVisibleRevisions(feedback.id(), List.of(material))).thenReturn(List.of(
                new FeedbackPorts.MaterialRevision(material,
                        new FeedbackPorts.Revision(version, "新版本"),
                        null, "ACCEPTED", "内容已修订")));

        var detail = queries.detail(SUBMITTER, AccessLevel.STUDENT, feedback.id());

        assertThat(detail).isInstanceOf(FeedbackViews.StudentFeedbackDetail.class);
        var student = (FeedbackViews.StudentFeedbackDetail) detail;
        assertThat(student.stage()).isEqualTo("pending");
        assertThat(student.targetType()).isEqualTo("section");
        assertThat(student.targetLabel()).isEqualTo("第一节");
        assertThat(student.coursePath()).containsExactly("物理", "测量");
        assertThat(student.canDispute()).isFalse();
        assertThat(student.evidenceSummary().count()).isEqualTo(2);
        assertThat(student.materialRevisions()).singleElement().satisfies(revision -> {
            assertThat(revision.materialId()).isEqualTo(material);
            assertThat(revision.currentAvailableVersion().versionNote()).isEqualTo("新版本");
        });
    }

    @Test
    void rejectsInboxReadsFromAccountsWithoutHandlingCapability() {
        assertThatThrownBy(() -> queries.inbox(SUBMITTER, AccessLevel.PENDING_TEACHER, null, 1, 20))
                .isInstanceOfSatisfying(FeedbackFailure.class, failure -> {
                    assertThat(failure.status()).isEqualTo(403);
                    assertThat(failure.code()).isEqualTo("FB-4403");
                });
        verify(revisions, org.mockito.Mockito.never()).studentVisibleRevisions(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void materialDetailKeepsTheTargetVersionAndEvidence() {
        UUID material = UUID.randomUUID();
        UUID version = UUID.randomUUID();
        FeedbackEntity materialFeedback = FeedbackEntity.create(UUID.randomUUID(),
                new SubmissionDetails(SUBMITTER,
                        new FeedbackPorts.Target(FeedbackPorts.TargetType.MATERIAL, version, null, null),
                        "资料", null, FeedbackType.MATERIAL_CONTENT, "资料内容有误", Instant.now()),
                new FeedbackViews.FeedbackAssignee(MAINTAINER, "李老师", "teacher"), null,
                FeedbackDigests.sha256("v2"), "submit-key-2", FeedbackDigests.sha256("payload-2"));
        when(feedbacks.find(materialFeedback.id())).thenReturn(Optional.of(materialFeedback));
        when(feedbacks.relatedMaterials(materialFeedback.id())).thenReturn(
                List.of(new FeedbackViews.FeedbackRelatedMaterial(material, version)));
        when(feedbacks.events(materialFeedback.id())).thenReturn(List.of());
        when(revisions.studentVisibleRevisions(materialFeedback.id(), List.of(material))).thenReturn(List.of());

        var student = (FeedbackViews.StudentFeedbackDetail) queries.detail(SUBMITTER, AccessLevel.STUDENT,
                materialFeedback.id());
        var handler = (FeedbackViews.HandlerFeedbackDetail) queries.detail(MAINTAINER, AccessLevel.TEACHER,
                materialFeedback.id());

        assertThat(student.targetVersion()).isEqualTo(version);
        assertThat(student.evidenceSummary().versionId()).isEqualTo(version);
        assertThat(student.targetType()).isEqualTo("material");
        assertThat(handler.targetVersion()).isEqualTo(version);
        assertThat(handler.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.versionId()).isEqualTo(version);
            assertThat(evidence.relatedMaterials()).containsExactly(
                    new FeedbackViews.FeedbackRelatedMaterial(material, version));
        });
    }
}
