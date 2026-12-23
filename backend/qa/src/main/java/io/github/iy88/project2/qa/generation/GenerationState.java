package io.github.iy88.project2.qa.generation;

public enum GenerationState {
    QUEUED,
    RUNNING,
    COMPLETED,
    FAILED;

    static GenerationState terminalFromStream(String value) {
        return switch (value) {
            case "COMPLETED" -> COMPLETED;
            case "FAILED" -> FAILED;
            case null, default -> null;
        };
    }

    public boolean terminal() {
        return this == COMPLETED || this == FAILED;
    }
}
