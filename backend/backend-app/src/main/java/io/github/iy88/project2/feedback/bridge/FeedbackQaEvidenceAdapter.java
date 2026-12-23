package io.github.iy88.project2.feedback.bridge;

import io.github.iy88.project2.feedback.FeedbackFailure;
import io.github.iy88.project2.feedback.FeedbackViews;
import io.github.iy88.project2.feedback.QaFeedbackEvidence;
import io.github.iy88.project2.qa.QaFailure;
import io.github.iy88.project2.qa.QaPorts;
import io.github.iy88.project2.qa.QaViews;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Explicit typed adapter; keeps QA failures and feedback business errors distinct. */
final class FeedbackQaEvidenceAdapter implements QaFeedbackEvidence {
    private final QaPorts.FeedbackEvidencePort port;

    FeedbackQaEvidenceAdapter(QaPorts.FeedbackEvidencePort port) {
        this.port = port;
    }

    @Override
    public EvidenceBinding bindInTx(UUID feedbackId, UUID actorId, String targetType, UUID targetId) {
        QaPorts.EvidenceBinding binding;
        try {
            binding = port.bindInTx(feedbackId, actorId, targetType, targetId);
        } catch (RuntimeException failure) {
            throw translate(failure);
        }
        if (binding == null) {
            throw new FeedbackFailure(404, "FB-4404", "反馈目标不存在或不可见。");
        }
        return new EvidenceBinding(binding.fingerprint(), binding.questionVersionId(),
                binding.answerVersionId(), toSet(binding.citationIds()), toSet(binding.relatedMaterialIds()));
    }

    @Override
    public FeedbackViews.FeedbackQuestion ownerContext(UUID feedbackId, UUID ownerId, UUID questionVersionId,
            UUID answerVersionId, List<UUID> citationIds, List<UUID> materialIds) {
        var context = port.ownerContext(feedbackId, ownerId).orElse(null);
        if (context == null || !questionVersionId.equals(context.questionVersionId())
                || !answerVersionId.equals(context.answerVersionId())) {
            return null;
        }
        var remaining = new LinkedHashSet<>(citationIds);
        var sources = context.citations().stream()
                .filter(view -> answerVersionId.equals(view.answerVersionId())
                        && materialIds.contains(view.materialId()) && remaining.remove(view.citationId()))
                .map(view -> new FeedbackViews.FeedbackSource(view.titleSnapshot(), view.fileNameSnapshot(),
                        view.courseTitleSnapshot(), view.ordinal(), locators(view.locators())))
                .toList();
        var origin = context.origin();
        return new FeedbackViews.FeedbackQuestion(context.sessionId(), context.question(), context.answerVersion(),
                origin.courseTitle(), origin.sectionTitle(), origin.materialTitle(), sources);
    }

    @Override
    public ReadOnlyEvidence readFeedbackEvidence(UUID feedbackId, UUID viewer) {
        QaViews.ReadOnlyEvidence data;
        try {
            data = port.readFeedbackEvidence(feedbackId, viewer);
        } catch (RuntimeException failure) {
            throw translate(failure);
        }
        if (data == null) {
            throw FeedbackFailure.unavailable();
        }
        validateReadable(data);
        List<UUID> boundIds = data.citationIds() == null ? List.of() : List.copyOf(data.citationIds());
        Set<UUID> remaining = new LinkedHashSet<>(boundIds);
        List<QaFeedbackEvidence.Citation> citations = toCitations(data.citations(), remaining);
        List<QaFeedbackEvidence.Part> parts = List.of(new QaFeedbackEvidence.Part(
                data.answerVersionId().toString(), "GENERAL", data.content(),
                boundIds.stream().filter(id -> !remaining.contains(id)).toList()));
        return new ReadOnlyEvidence(feedbackId, data.questionVersionId(), data.questionText(),
                data.answerVersionId(), parts, citations);
    }

    private static void validateReadable(QaViews.ReadOnlyEvidence data) {
        if (!data.contentAuthorized()) {
            throw new FeedbackFailure(403, "FB-4403", "无权读取该反馈证据。");
        }
        if (data.questionVersionId() == null || data.answerVersionId() == null
                || data.questionText() == null || data.content() == null) {
            throw FeedbackFailure.unavailable();
        }
    }

    private static List<QaFeedbackEvidence.Citation> toCitations(
            List<QaViews.CitationView> views, Set<UUID> remaining) {
        List<QaFeedbackEvidence.Citation> citations = new ArrayList<>();
        if (views == null) {
            return citations;
        }
        for (QaViews.CitationView view : views) {
            if (view == null || view.citationId() == null || !remaining.remove(view.citationId())) {
                continue;
            }
            citations.add(toCitation(view));
        }
        return citations;
    }

    private static QaFeedbackEvidence.Citation toCitation(QaViews.CitationView view) {
        if (view.materialId() == null || view.materialVersionId() == null
                || view.materialFileId() == null || view.titleSnapshot() == null) {
            throw FeedbackFailure.unavailable();
        }
        return new QaFeedbackEvidence.Citation(view.citationId(), view.materialId(),
                view.materialVersionId(), view.materialFileId(), view.titleSnapshot(),
                locators(view.locators()), view.ordinal());
    }

    private static List<QaFeedbackEvidence.Locator> locators(List<QaViews.LocatorView> locators) {
        if (locators == null) {
            return List.of();
        }
        return locators.stream().filter(java.util.Objects::nonNull)
                .map(locator -> new QaFeedbackEvidence.Locator(locator.unitRef(), locator.start(),
                        locator.end()))
                .toList();
    }

    private static Set<UUID> toSet(List<UUID> values) {
        return values == null ? null : new LinkedHashSet<>(values);
    }

    private static FeedbackFailure translate(RuntimeException failure) {
        if (failure instanceof FeedbackFailure feedback) {
            return feedback;
        }
        if (failure instanceof QaFailure qa) {
            return switch (qa.status()) {
                case 403 -> new FeedbackFailure(403, "FB-4403", "无权读取该反馈证据。");
                case 404 -> new FeedbackFailure(404, "FB-4404", "反馈目标不存在或不可见。");
                case 409 -> {
                    if ("SESSION_DELETED".equals(qa.code())) {
                        yield new FeedbackFailure(409, "FB-4412",
                                "会话已删除且没有可保留证据，不能建立新的反馈关联。");
                    }
                    if ("SESSION_ARCHIVED".equals(qa.code())) {
                        yield new FeedbackFailure(409, "SESSION_ARCHIVED", qa.getMessage());
                    }
                    yield new FeedbackFailure(409, qa.code(), qa.getMessage(), qa.details());
                }
                case 422 -> {
                    if ("QA_TARGET_NOT_FEEDBACKABLE".equals(qa.code())) {
                        yield new FeedbackFailure(422, "FB-4401", qa.getMessage());
                    }
                    yield new FeedbackFailure(422, qa.code(), qa.getMessage(), qa.details());
                }
                default -> qa.status() >= 500
                        ? FeedbackFailure.unavailable()
                        : new FeedbackFailure(qa.status(), qa.code(), qa.getMessage(), qa.details());
            };
        }
        return FeedbackFailure.unavailable();
    }
}
