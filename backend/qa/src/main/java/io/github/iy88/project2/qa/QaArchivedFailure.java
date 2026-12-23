package io.github.iy88.project2.qa;

/**
 * Raised after the dependency check archived a session. The archive mutation must commit even
 * though the HTTP response is a 409 error carrying the archived snapshot.
 */
public final class QaArchivedFailure extends RuntimeException {
    private final QaViews.SessionSnapshot snapshot;

    public QaArchivedFailure(QaViews.SessionSnapshot snapshot) {
        super("会话已归档，仅可继续阅读。");
        this.snapshot = snapshot;
    }

    public QaViews.SessionSnapshot snapshot() {
        return snapshot;
    }
}
