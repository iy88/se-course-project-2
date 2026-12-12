package io.github.iy88.project2.acceptance;

import java.util.concurrent.atomic.AtomicReference;

// TODO(#78, #79): Remove this process-local acceptance state once the production readiness and
// publication status ports provide the same progress information.
public final class AcceptanceState {
    private final AtomicReference<String> phase = new AtomicReference<>("STARTING");
    private final AtomicReference<String> lastError = new AtomicReference<>();
    private final AtomicReference<String> credentialsPath = new AtomicReference<>();

    public String phase() {
        return phase.get();
    }

    public void phase(String value) {
        phase.set(value);
    }

    public String lastError() {
        return lastError.get();
    }

    public void failed(Throwable failure) {
        lastError.set(failure.getClass().getSimpleName());
        phase.set("FAILED");
    }

    public String credentialsPath() {
        return credentialsPath.get();
    }

    public void credentialsPath(String value) {
        credentialsPath.set(value);
    }
}
