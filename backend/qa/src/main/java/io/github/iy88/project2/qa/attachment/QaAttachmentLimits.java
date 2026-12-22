package io.github.iy88.project2.qa.attachment;

/** Bounded resource limits checked before an upload can be bound to a session attachment. */
public record QaAttachmentLimits(int maxPdfPages, int maxImageDimension, long maxImagePixels,
        long maxZipEntryBytes, long maxZipTotalBytes, int maxZipEntries) {
    public static final int DEFAULT_MAX_PDF_PAGES = 100;
    public static final int DEFAULT_MAX_IMAGE_DIMENSION = 4096;
    public static final long DEFAULT_MAX_IMAGE_PIXELS = 16_000_000L;
    public static final long DEFAULT_MAX_ZIP_ENTRY_BYTES = 16L * 1024 * 1024;
    public static final long DEFAULT_MAX_ZIP_TOTAL_BYTES = 64L * 1024 * 1024;
    public static final int DEFAULT_MAX_ZIP_ENTRIES = 2048;

    public QaAttachmentLimits {
        if (maxPdfPages < 1 || maxImageDimension < 1 || maxImagePixels < 1
                || maxZipEntryBytes < 1 || maxZipTotalBytes < maxZipEntryBytes || maxZipEntries < 1) {
            throw new IllegalArgumentException("QA attachment limits must be positive and ordered.");
        }
    }

    public static QaAttachmentLimits defaults() {
        return new QaAttachmentLimits(DEFAULT_MAX_PDF_PAGES, DEFAULT_MAX_IMAGE_DIMENSION,
                DEFAULT_MAX_IMAGE_PIXELS, DEFAULT_MAX_ZIP_ENTRY_BYTES, DEFAULT_MAX_ZIP_TOTAL_BYTES,
                DEFAULT_MAX_ZIP_ENTRIES);
    }
}
