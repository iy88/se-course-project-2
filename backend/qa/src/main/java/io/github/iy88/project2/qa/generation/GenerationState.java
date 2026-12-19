package io.github.iy88.project2.qa.generation;

public enum GenerationState {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED;

    public boolean terminal() {
        return this == COMPLETED || this == FAILED;
    }
}
