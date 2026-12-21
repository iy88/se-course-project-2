package io.github.iy88.project2.feedback;

import io.github.iy88.project2.notification.ActiveAdministratorReader;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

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
            boolean matches = draft.type() == FeedbackType.ANSWER_ERROR
                    ? draft.targetId().equals(binding.answerVersionId()) : binding.citationIds().contains(draft.targetId());
            if (!matches || binding.fingerprint().isBlank() || binding.questionVersionId() == null
                    || binding.answerVersionId() == null || binding.citationIds() == null
                    || binding.relatedMaterialIds() == null) {
                throw FeedbackFailure.unavailable();
            }
            return binding;
        } catch (FeedbackFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw FeedbackFailure.unavailable();
        }
    }

    static List<FeedbackViews.Evidence> read(QaFeedbackEvidence qa, FeedbackEntity feedback) {
        try {
            var data = qa.readFeedbackEvidence(feedback.id(), feedback.assigneeId());
            if (!feedback.id().equals(data.feedbackId()) || !feedback.qa.questionVersionId().equals(data.questionVersionId())
                    || !feedback.qa.answerVersionId().equals(data.answerVersionId())) {
                throw new FeedbackFailure(403, "FB-4403", "证据与当前反馈不匹配。");
            }
            return project(feedback, data);
        } catch (FeedbackFailure failure) {
            throw failure;
        } catch (RuntimeException failure) {
            throw FeedbackFailure.unavailable();
        }
    }

    private static List<FeedbackViews.Evidence> project(FeedbackEntity feedback, QaFeedbackEvidence.ReadOnlyEvidence data) {
        Set<UUID> citations = new HashSet<>(feedback.qa.citationIds());
        if (data.parts().stream().anyMatch(part -> !citations.containsAll(part.citationIds()))) {
            throw new FeedbackFailure(403, "FB-4403", "证据与当前反馈不匹配。");
        }
        List<FeedbackViews.Evidence> evidence = new ArrayList<>();
        evidence.add(new FeedbackViews.QuestionEvidence(data.questionVersionId(), "question", data.questionVersionId(),
                "问题", null, List.of(), data.text()));
        evidence.add(new FeedbackViews.AnswerEvidence(data.answerVersionId(), "answer", data.answerVersionId(),
                "回答", null, List.of(), data.parts()));
        for (var citation : data.citations()) {
            if (!citations.remove(citation.citationId()) || !feedback.qa.materialIds().contains(citation.materialId())) {
                throw new FeedbackFailure(403, "FB-4403", "证据与当前反馈不匹配。");
            }
            var material = new FeedbackViews.FeedbackRelatedMaterial(citation.materialId(), citation.materialVersionId());
            evidence.add(new FeedbackViews.CitationEvidence(citation.materialVersionId(), "citation", citation.citationId(),
                    citation.titleSnapshot(), citation.materialFileId(), List.of(material), citation.locators()));
        }
        if (!citations.isEmpty()) {
            throw FeedbackFailure.unavailable();
        }
        return List.copyOf(evidence);
    }
}
