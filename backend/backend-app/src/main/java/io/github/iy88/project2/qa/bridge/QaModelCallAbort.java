package io.github.iy88.project2.qa.bridge;

/** Internal marker so provider callback exceptions abort the stream rather than retry it. */
final class QaModelCallAbort extends RuntimeException {
    @java.io.Serial
    private static final long serialVersionUID = 1L;

    QaModelCallAbort(Throwable cause) {
        super(cause);
    }
}
