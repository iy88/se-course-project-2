package io.github.iy88.project2.qa.attachment;

/** Lifecycle of the private object bound to one temporary QA attachment upload. */
public enum QaAttachmentObjectState {
    ISSUED,
    CONFIRMED,
    CLEANUP_PENDING,
    DELETED
}
