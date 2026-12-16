package io.github.iy88.project2.material.kernel;

/**
 * Lifecycle of one material version. The material row itself has no status; the current available
 * version pointer is derived from the single AVAILABLE row.
 */
public enum MaterialVersionStatus {
    EDITING,
    PENDING_REVIEW,
    APPROVED_PENDING_PUBLICATION,
    PUBLICATION_FAILED,
    PUBLICATION_INVALIDATED,
    AVAILABLE,
    SUPERSEDED,
    REJECTED,
    WITHDRAWN,
    OFF_SHELF;

    public boolean candidate() {
        return this == PENDING_REVIEW || this == APPROVED_PENDING_PUBLICATION || this == PUBLICATION_FAILED;
    }

    public boolean editable() {
        return this == EDITING;
    }

    public boolean publicEligible() {
        return this == AVAILABLE;
    }
}
