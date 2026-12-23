package io.github.iy88.project2.feedback;

import io.github.iy88.project2.contracts.course.FeedbackPorts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class FeedbackMaterialScopeTest {
    private final FeedbackRepository feedbacks = mock(FeedbackRepository.class);
    private final FeedbackMaterialScope scope = new FeedbackMaterialScope(feedbacks);

    @Test
    void rejectsTargetIdWithoutBoundMaterial() {
        UUID feedbackId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        FeedbackEntity feedback = mock(FeedbackEntity.class);
        when(feedbacks.find(feedbackId)).thenReturn(Optional.of(feedback));
        when(feedback.targetType()).thenReturn(FeedbackPorts.TargetType.MATERIAL);
        when(feedback.targetId()).thenReturn(materialId);

        assertThat(scope.allowsMaterial(feedbackId, materialId)).isFalse();
        assertThat(scope.allowsMaterial(feedbackId, UUID.randomUUID())).isFalse();
    }

    @Test
    void matchesARelatedMaterialAndRejectsEverythingElse() {
        UUID feedbackId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        FeedbackEntity feedback = mock(FeedbackEntity.class);
        when(feedbacks.find(feedbackId)).thenReturn(Optional.of(feedback));
        when(feedback.targetType()).thenReturn(FeedbackPorts.TargetType.SECTION);
        when(feedbacks.relatedMaterials(feedbackId)).thenReturn(List.of(
                new FeedbackViews.FeedbackRelatedMaterial(materialId, UUID.randomUUID())));

        assertThat(scope.allowsMaterial(feedbackId, materialId)).isTrue();
        assertThat(scope.allowsMaterial(null, materialId)).isFalse();
        assertThat(scope.allowsMaterial(feedbackId, null)).isFalse();
        assertThat(scope.allowsMaterial(UUID.randomUUID(), materialId)).isFalse();
    }

    @Test
    void resolvesTheMaterialOfAMaterialVersionTargetFromItsEvidenceBinding() {
        UUID feedbackId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        FeedbackEntity feedback = mock(FeedbackEntity.class);
        when(feedbacks.find(feedbackId)).thenReturn(Optional.of(feedback));
        when(feedback.targetType()).thenReturn(FeedbackPorts.TargetType.MATERIAL);
        when(feedback.targetId()).thenReturn(versionId);
        when(feedbacks.relatedMaterials(feedbackId)).thenReturn(List.of(
                new FeedbackViews.FeedbackRelatedMaterial(materialId, versionId)));

        assertThat(scope.allowsMaterial(feedbackId, materialId)).isTrue();
        assertThat(scope.allowsMaterial(feedbackId, versionId)).isFalse();
    }
}
