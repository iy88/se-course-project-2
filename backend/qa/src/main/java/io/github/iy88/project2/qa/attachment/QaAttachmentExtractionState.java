package io.github.iy88.project2.qa.attachment;

/** Internal on-demand extraction state for one confirmed attachment fingerprint. */
public enum QaAttachmentExtractionState {
    NOT_EXTRACTED,
    EXTRACTING,
    READY,
    FAILED
}
