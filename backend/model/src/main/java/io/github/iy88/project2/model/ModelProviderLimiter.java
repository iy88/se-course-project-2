package io.github.iy88.project2.model;

import io.github.iy88.project2.contracts.course.ModelUsagePort;
import java.time.Instant;

/** Shared provider quota admission. Acquisition happens outside any budget transaction. */
public interface ModelProviderLimiter {

    enum DenialReason { REQUEST_LIMIT, TOKEN_LIMIT, IN_FLIGHT, UNAVAILABLE }

    record PermitRequest(String quotaGroup, String provider, String model,
            ModelUsagePort.Operation operation, ModelUsagePort.Purpose purpose, long estimatedTokens,
            Instant deadline) {
        public PermitRequest {
            if (quotaGroup == null || quotaGroup.isBlank() || provider == null || provider.isBlank()
                    || model == null || model.isBlank() || operation == null || purpose == null
                    || deadline == null) {
                throw new IllegalArgumentException("Provider permit request is invalid");
            }
            if (estimatedTokens < -1) {
                throw new IllegalArgumentException("Estimated provider tokens must not be negative");
            }
        }
    }

    record Permit(String permitRef, String quotaGroup, Instant grantedAt, Instant sendBefore, Instant expiresAt) implements Decision { }

    record Denied(DenialReason reason, Instant retryAt) implements Decision { }

    sealed interface Decision permits Permit, Denied { }

    Decision acquire(PermitRequest request);

    void release(String permitRef);
}
