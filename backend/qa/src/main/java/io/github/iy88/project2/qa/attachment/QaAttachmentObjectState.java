package io.github.iy88.project2.qa.attachment;

/** Lifecycle of the private object bound to one temporary QA attachment upload. */
public enum QaAttachmentObjectState {
    ISSUED,
    STAGED,
    CONFIRMED,
    CLEANUP_PENDING,
    CLEANUP_CLAIMED,
    DELETED
}
