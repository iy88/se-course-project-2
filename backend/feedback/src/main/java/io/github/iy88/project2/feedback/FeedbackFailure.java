package io.github.iy88.project2.feedback;

import java.util.List;
import java.util.Map;

/**
 * Failure raised by the feedback module. The HTTP adapter maps it onto the shared API error
 * envelope, so the domain layer stays independent of the web module.
 */
public final class FeedbackFailure extends RuntimeException {
    private static final Map<String, ?> NO_DETAILS = Map.of();

    private final int status;
    private final String code;
    private final transient Map<String, ?> details;

    public FeedbackFailure(int status, String code, String message) {
        this(status, code, message, NO_DETAILS);
    }

    public FeedbackFailure(int status, String code, String message, Map<String, ?> details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = Map.copyOf(details);
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, ?> details() {
        return details;
    }

    public static FeedbackFailure input(String field) {
        return new FeedbackFailure(422, "INVALID_REQUEST", "请检查提交的内容。", Map.of("fields", List.of(field)));
    }

    public static FeedbackFailure notFound() {
        return new FeedbackFailure(404, "FEEDBACK_NOT_FOUND", "反馈不存在或不可见。");
    }

    public static FeedbackFailure targetNotFound() {
        return new FeedbackFailure(404, "FEEDBACK_TARGET_NOT_FOUND", "纠错目标不可见，或已更新。");
    }

    public static FeedbackFailure forbidden() {
        return new FeedbackFailure(403, "FEEDBACK_FORBIDDEN", "你没有处理该反馈的权限。");
    }

    public static FeedbackFailure stageConflict(String message) {
        return new FeedbackFailure(409, "FEEDBACK_STAGE_CONFLICT", message);
    }

    public static FeedbackFailure revisionConflict(long currentRevision) {
        return new FeedbackFailure(409, "FEEDBACK_REVISION_CONFLICT", "反馈已被更新，请刷新后重试。",
                Map.of("revision", currentRevision));
    }

    public static FeedbackFailure alreadySubmitted(Object existingFeedbackId, Object existingStage) {
        return new FeedbackFailure(409, "FEEDBACK_ALREADY_SUBMITTED", "你已提交过同一反馈，可查看原反馈记录。",
                Map.of("existingFeedbackId", existingFeedbackId, "existingStage", existingStage));
    }

    static FeedbackFailure qaDuplicate(FeedbackEntity existing) {
        return new FeedbackFailure(409, "FB-4409", "已提交过同一反馈，请查看原反馈或提出异议。",
                Map.of("existingFeedbackId", existing.id(), "existingStage", existing.stage().wireValue()));
    }

    public static FeedbackFailure unavailable() {
        return new FeedbackFailure(503, "FEEDBACK_UNAVAILABLE", "暂时无法提交反馈，请稍后重试。");
    }
}
