package io.github.iy88.project2.qa.attachment;

/** Domain failure raised by the temporary QA attachment slice. */
public final class QaAttachmentFailure extends RuntimeException {
    private final int statusCode;
    private final String code;

    public QaAttachmentFailure(int statusCode, String code, String message) {
        super(message);
        this.statusCode = statusCode;
        this.code = code;
    }

    public int statusCode() {
        return statusCode;
    }

    public String code() {
        return code;
    }

    public static QaAttachmentFailure invalidRequest(String message) {
        return new QaAttachmentFailure(422, "INVALID_REQUEST", message);
    }

    public static QaAttachmentFailure notFound() {
        return new QaAttachmentFailure(404, "QA_NOT_FOUND", "The attachment is not visible.");
    }

    public static QaAttachmentFailure requestReused() {
        return new QaAttachmentFailure(409, "REQUEST_ID_REUSED", "The request identifier was used for different content.");
    }

    public static QaAttachmentFailure uploadAlreadyConfirmed() {
        return new QaAttachmentFailure(409, "UPLOAD_ALREADY_CONFIRMED", "The upload was already confirmed.");
    }

    public static QaAttachmentFailure uploadNotFound() {
        return new QaAttachmentFailure(409, "UPLOAD_NOT_FOUND", "The upload was not found.");
    }

    public static QaAttachmentFailure uploadMismatch(String message) {
        return new QaAttachmentFailure(409, "UPLOAD_MISMATCH", message);
    }

    public static QaAttachmentFailure attachmentMissing() {
        return new QaAttachmentFailure(410, "ATTACHMENT_MISSING", "The original attachment is missing.");
    }

    public static QaAttachmentFailure attachmentExpired() {
        return new QaAttachmentFailure(410, "ATTACHMENT_EXPIRED", "The attachment has expired.");
    }

    public static QaAttachmentFailure sourceUnavailable() {
        return new QaAttachmentFailure(409, "SOURCE_UNAVAILABLE", "The source can no longer be opened.");
    }

    public static QaAttachmentFailure sessionArchived() {
        return new QaAttachmentFailure(409, "SESSION_ARCHIVED", "The session is read-only.");
    }

    public static QaAttachmentFailure storageUnavailable() {
        return new QaAttachmentFailure(503, "STORAGE_UNAVAILABLE", "Attachment storage is temporarily unavailable.");
    }

    public static QaAttachmentFailure unavailable() {
        return new QaAttachmentFailure(503, "DEPENDENCY_UNAVAILABLE", "The dependency is temporarily unavailable.");
    }
}
