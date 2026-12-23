package io.github.iy88.project2.feedback;

import io.github.iy88.project2.notification.ActiveAdministratorReader;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Authorizes the current handler and restricts the projection to the original QA binding. */
@Service
public class QaEvidenceScope {
    private final FeedbackRepository feedbacks;
    private final ActiveAdministratorReader administrators;

    QaEvidenceScope(FeedbackRepository feedbacks, ActiveAdministratorReader administrators) {
        this.feedbacks = feedbacks;
        this.administrators = administrators;
    }

    /** QA can check the handler without calling feedback detail and recursively reading evidence. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public boolean canReadEvidence(UUID feedbackId, UUID viewerId) {
        return feedbackId != null && viewerId != null && feedbacks.find(feedbackId)
                .filter(feedback -> allows(feedback, viewerId)).isPresent();
    }

    boolean allows(FeedbackEntity feedback, UUID viewerId) {
        if (!feedback.type().isQa() || feedback.qa == null || !viewerId.equals(feedback.assigneeId())
                || viewerId.equals(feedback.submitterId())) {
            return false;
        }
        try {
            return administrators.listActiveAdministratorIds().contains(viewerId);
        } catch (FeedbackFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw FeedbackFailure.unavailable();
        }
    }

    static QaFeedbackEvidence.EvidenceBinding bind(QaFeedbackEvidence qa, UUID id, UUID actor, FeedbackDraft draft) {
        try {
            var binding = qa.bindInTx(id, actor, draft.type().targetWireValue(), draft.targetId());
            if (binding == null) {
                throw new FeedbackFailure(404, "FB-4404", "反馈目标不存在或不可见。");
            }
            requireValidBinding(binding);
            boolean qaBindingShapeValid = qaBindingShapeValid(draft, binding);
            boolean targetMatches = targetMatches(draft, binding);
            if (!targetMatches) {
                throw new FeedbackFailure(404, "FB-4404", "反馈目标不存在或不可见。");
            }
            if (!qaBindingShapeValid) {
                throw FeedbackFailure.unavailable();
            }
            return binding;
        } catch (FeedbackFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw FeedbackFailure.unavailable();
        }
    }

    private static void requireValidBinding(QaFeedbackEvidence.EvidenceBinding binding) {
        if (binding.fingerprint() == null || binding.fingerprint().isBlank()
                || binding.questionVersionId() == null || binding.answerVersionId() == null
                || binding.citationIds() == null || binding.relatedMaterialIds() == null
                || binding.citationIds().stream().anyMatch(Objects::isNull)
                || binding.relatedMaterialIds().stream().anyMatch(Objects::isNull)) {
            throw FeedbackFailure.unavailable();
        }
    }

    private static boolean qaBindingShapeValid(FeedbackDraft draft,
            QaFeedbackEvidence.EvidenceBinding binding) {
        return draft.type() == FeedbackType.CITATION_ISSUE
                ? binding.citationIds().size() == 1 && binding.citationIds().contains(draft.targetId())
                        && binding.relatedMaterialIds().size() == 1
                : binding.citationIds().isEmpty() == binding.relatedMaterialIds().isEmpty();
    }

    private static boolean targetMatches(FeedbackDraft draft,
            QaFeedbackEvidence.EvidenceBinding binding) {
        return draft.type() == FeedbackType.ANSWER_ERROR
                ? draft.targetId().equals(binding.answerVersionId())
                : binding.citationIds().contains(draft.targetId());
    }

    static List<FeedbackViews.Evidence> read(QaFeedbackEvidence qa, FeedbackEntity feedback) {
        try {
            var data = qa.readFeedbackEvidence(feedback.id(), feedback.assigneeId());
            if (data == null || feedback.qa == null) {
                throw FeedbackFailure.unavailable();
            }
            if (!feedback.id().equals(data.feedbackId()) || !feedback.qa.questionVersionId().equals(data.questionVersionId())
                    || !feedback.qa.answerVersionId().equals(data.answerVersionId())) {
                throw new FeedbackFailure(403, "FB-4403", "证据与当前反馈不匹配。");
            }
            if (data.text() == null || data.parts() == null) {
                throw FeedbackFailure.unavailable();
            }
            return project(feedback, data);
        } catch (FeedbackFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw FeedbackFailure.unavailable();
        }
    }

    private static List<FeedbackViews.Evidence> project(FeedbackEntity feedback, QaFeedbackEvidence.ReadOnlyEvidence data) {
        Set<UUID> citations = new LinkedHashSet<>(feedback.qa.citationIds());
        if (data.parts().stream().anyMatch(part -> part == null || part.citationIds() == null
                || part.citationIds().stream().anyMatch(Objects::isNull)
                || !citations.containsAll(part.citationIds()))) {
            throw new FeedbackFailure(403, "FB-4403", "证据与当前反馈不匹配。");
        }
        String answerText = data.parts().stream()
                .map(QaFeedbackEvidence.Part::markdown)
                .filter(Objects::nonNull)
                .collect(Collectors.joining("\n\n"));
        List<FeedbackViews.Evidence> evidence = new ArrayList<>();
        evidence.add(new FeedbackViews.QuestionEvidence(data.questionVersionId(), "question", data.questionVersionId(),
                "问题", null, List.of(), data.questionVersionId(), data.answerVersionId(), null, data.text()));
        evidence.add(new FeedbackViews.AnswerEvidence(data.answerVersionId(), "answer", data.answerVersionId(),
                "回答", null, List.of(), data.questionVersionId(), data.answerVersionId(), null, answerText));
        for (var citation : data.citations()) {
            if (citation == null || citation.citationId() == null || citation.materialId() == null
                    || !citations.remove(citation.citationId())
                    || !feedback.qa.materialIds().contains(citation.materialId())) {
                throw new FeedbackFailure(403, "FB-4403", "证据与当前反馈不匹配。");
            }
            var material = new FeedbackViews.FeedbackRelatedMaterial(citation.materialId(), citation.materialVersionId());
            evidence.add(new FeedbackViews.CitationEvidence(citation.materialVersionId(), "citation", citation.citationId(),
                    citation.titleSnapshot(), citation.materialFileId(), List.of(material),
                    data.questionVersionId(), data.answerVersionId(), citation.citationId(), null, citation.ordinal()));
        }
        if (!citations.isEmpty()) {
            throw new FeedbackFailure(403, "FB-4403", "证据与当前反馈不匹配。");
        }
        return List.copyOf(evidence);
    }
}
