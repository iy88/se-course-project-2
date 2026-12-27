package io.github.iy88.project2.model;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

final class RecordingLimiter implements ModelProviderLimiter {
    private final Clock clock;
    final List<PermitRequest> requests = new ArrayList<>();
    final List<String> verified = new ArrayList<>();
    final List<String> released = new ArrayList<>();
    Runnable afterClaim = () -> { };
    private Instant sendBefore;
    private Instant expiresAt;

    RecordingLimiter(Clock clock) {
        this.clock = clock;
    }

    void reset() {
        afterClaim = () -> { };
        requests.clear();
        verified.clear();
        released.clear();
        sendBefore = null;
        expiresAt = null;
    }

    void window(Instant sendBefore, Instant expiresAt) {
        this.sendBefore = sendBefore;
        this.expiresAt = expiresAt;
    }

    @Override
    public Decision acquire(PermitRequest request) {
        requests.add(request);
        Instant grantedAt = clock.instant();
        Instant send = sendBefore == null ? request.deadline() : sendBefore;
        Instant expiry = expiresAt == null ? request.deadline().plusSeconds(1) : expiresAt;
        return Permit.of(request.callId(), request.quotaGroup(), grantedAt, send, expiry);
    }

    @Override
    public boolean verify(Permit permit, Instant now) {
        verified.add(permit.permitRef());
        if (verified.size() == 3) {
            afterClaim.run();
        }
        return now.isBefore(permit.sendBefore()) && now.isBefore(permit.expiresAt());
    }

    @Override
    public Decision acquireWhenReady(PermitRequest request) {
        return acquire(request);
    }

    @Override
    public boolean renew(Permit permit) {
        return clock.instant().isBefore(permit.expiresAt());
    }

    @Override
    public void release(Permit permit, Long actualTokens, boolean throttled) {
        released.add(permit.permitRef());
    }
}
