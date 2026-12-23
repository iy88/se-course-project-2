package io.github.iy88.project2.qa.attachment;

/** Bounded PDF structure check used at confirmation without extracting document text. */
@FunctionalInterface
public interface QaAttachmentPdfInspector {
    int pageCount(byte[] content) throws InvalidPdfException;

    final class InvalidPdfException extends Exception {
        private static final long serialVersionUID = 1L;

        public InvalidPdfException(String message) {
            super(message);
        }

        public InvalidPdfException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
