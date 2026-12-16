package io.github.iy88.project2.material.kernel;

public enum MaterialUploadState {
    ISSUED,
    CONFIRMED,
    REPLACED,
    REMOVED,
    FAILED;

    public boolean active() {
        return this == ISSUED || this == CONFIRMED || this == FAILED;
    }
}
