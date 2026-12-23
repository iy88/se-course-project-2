package io.github.iy88.project2.qa;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Failure raised by the QA session domain. The HTTP adapter maps it onto the shared API error
 * envelope so domain code stays independent of Spring MVC.
 */
public final class QaFailure extends RuntimeException {
    private static final Map<String, ?> NO_DETAILS = Map.of();

    private final int status;
    private final String code;
    private final transient Map<String, ?> details;
    private final Long retryAfterSeconds;

    public QaFailure(int status, String code, String message) {
        this(status, code, message, NO_DETAILS, null);
    }

    public QaFailure(int status, String code, String message, Map<String, ?> details) {
        this(status, code, message, details, null);
    }

    public QaFailure(int status, String code, String message, Map<String, ?> details,
            Long retryAfterSeconds) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details == null ? (Map<String, ?>) NO_DETAILS : Map.copyOf(details);
        this.retryAfterSeconds = retryAfterSeconds;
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

    public Long retryAfterSeconds() {
        return retryAfterSeconds;
    }

    public static QaFailure input(String field) {
        return new QaFailure(422, "INVALID_REQUEST", "请检查提交的内容。",
                Map.of("fields", List.of(field)));
    }

    public static QaFailure badRequest(String message) {
        return new QaFailure(400, "INVALID_REQUEST", message);
    }

    public static QaFailure notFound() {
        return new QaFailure(404, "QA_NOT_FOUND", "对象不存在或不可见。");
    }

    public static QaFailure forbidden() {
        return new QaFailure(403, "FORBIDDEN", "权限不足。");
    }

    public static QaFailure sessionArchived(QaViews.SessionSnapshot snapshot) {
        return new QaFailure(409, "SESSION_ARCHIVED", "会话已归档，仅可继续阅读。",
                Map.of("snapshot", snapshot));
    }

    public static QaFailure historyChanged(QaViews.SessionSnapshot snapshot) {
        return new QaFailure(409, "HISTORY_CHANGED", "会话记录已变化，请刷新后重试。",
                Map.of("snapshot", snapshot));
    }

    public static QaFailure generationInProgress(UUID answerVersionId) {
        return new QaFailure(409, "GENERATION_IN_PROGRESS", "当前会话正在生成回答。",
                answerVersionId == null ? NO_DETAILS : Map.of("answerVersionId", answerVersionId));
    }

    public static QaFailure requestIdReused() {
        return new QaFailure(409, "REQUEST_ID_REUSED", "请求标识已用于不同的请求内容。");
    }

    public static QaFailure contextLimitExceeded() {
        return new QaFailure(422, "QA_CONTEXT_LIMIT_EXCEEDED", "本轮输入超出模型上下文上限，请缩短输入或新建会话。");
    }

    public static QaFailure contextCountUnavailable() {
        return new QaFailure(503, "QA_CONTEXT_COUNT_UNAVAILABLE", "暂时无法确认模型上下文用量。");
    }

    public static QaFailure budgetExhausted(Long retryAfterSeconds) {
        return new QaFailure(429, "MODEL_BUDGET_EXCEEDED", "模型调用额度已用完。",
                NO_DETAILS, retryAfterSeconds);
    }

    public static QaFailure budgetConcurrencyLimited() {
        return new QaFailure(429, "MODEL_BUDGET_CONCURRENCY_LIMITED", "模型调用并发已达上限，请稍后重试。");
    }

    public static QaFailure unavailable() {
        return new QaFailure(503, "DEPENDENCY_UNAVAILABLE", "依赖服务暂不可用，请稍后重试。");
    }

    public static QaFailure sessionDeleted() {
        return new QaFailure(409, "SESSION_DELETED", "会话已删除且没有可保留证据。");
    }

    public static QaFailure targetNotFeedbackable() {
        return new QaFailure(422, "QA_TARGET_NOT_FEEDBACKABLE", "目标版本当前不可反馈。");
    }
}
