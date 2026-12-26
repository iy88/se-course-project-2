package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Instant;
import java.util.UUID;

/**
 * Shared provider quota admission. Acquisition happens outside any budget transaction. The permit
 * identity is the durable call ID so retries and duplicate deliveries cannot consume two slots.
 */
public interface ModelProviderLimiter {

    enum DenialReason { REQUEST_LIMIT, TOKEN_LIMIT, IN_FLIGHT, WAITING_TURN, PACING, PROVIDER_BACKOFF, UNAVAILABLE }

    record PermitRequest(UUID callId, String quotaGroup, String provider, String model,
            ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose, long estimatedTokens,
            Instant deadline) {
        public PermitRequest {
            if (callId == null || quotaGroup == null || quotaGroup.isBlank()
                    || provider == null || provider.isBlank()
                    || model == null || model.isBlank() || operation == null || purpose == null
                    || deadline == null) {
                throw new IllegalArgumentException("Provider permit request is invalid");
            }
            if (estimatedTokens < -1) {
                throw new IllegalArgumentException("Estimated provider tokens must not be negative");
            }
        }
    }

    record Permit(String permitRef, String quotaGroup, Instant grantedAt, Instant sendBefore, Instant expiresAt)
            implements Decision {
        public Permit {
            if (permitRef == null || permitRef.isBlank() || quotaGroup == null || quotaGroup.isBlank()
                    || grantedAt == null || sendBefore == null || expiresAt == null) {
                throw new IllegalArgumentException("Provider permit is invalid");
            }
        }

        public static Permit of(UUID callId, String quotaGroup, Instant grantedAt, Instant sendBefore,
                Instant expiresAt) {
            if (callId == null) {
                throw new IllegalArgumentException("Provider permit call ID is required");
            }
            return new Permit(callId.toString(), quotaGroup, grantedAt, sendBefore, expiresAt);
        }

        public UUID permitId() {
            return UUID.fromString(permitRef);
        }
    }

    record Denied(DenialReason reason, Instant retryAt) implements Decision { }

    sealed interface Decision permits Permit, Denied { }

    Decision acquire(PermitRequest request);

    /** Wait only for local capacity, before creating an attempt or reserving account credit. */
    default Decision acquireWhenReady(PermitRequest request) {
        return acquire(request);
    }

    /** Revalidates the permit immediately before outbound dispatch. Failures are treated as denial. */
    boolean verify(Permit permit, Instant now);

    /** Extends only the in-flight slot. This must not reopen dispatch or consume a new minute budget. */
    default boolean renew(Permit permit) {
        return false;
    }

    void release(String permitRef);

    /** Releases a permit using its routed quota group. */
    void release(Permit permit);

    /** A missing receipt keeps the full debit. A confirmed throttle applies to this model group only. */
    default void release(Permit permit, Long actualTokens, boolean throttled) {
        release(permit);
    }
}
