package io.github.iy88.project2.account.verification;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

@Embeddable
public class AccountSecurityRequestKey implements Serializable {
    @Column(name = "request_scope")
    private String requestScope;

    @Column(name = "operation")
    private String operation;

    @Column(name = "key_digest")
    private String keyDigest;

    protected AccountSecurityRequestKey() {
    }

    public AccountSecurityRequestKey(String requestScope, String operation, String keyDigest) {
        this.requestScope = requestScope;
        this.operation = operation;
        this.keyDigest = keyDigest;
    }

    public String requestScope() {
        return requestScope;
    }

    public String operation() {
        return operation;
    }

    public String keyDigest() {
        return keyDigest;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof AccountSecurityRequestKey key)) {
            return false;
        }
        return Objects.equals(requestScope, key.requestScope) && Objects.equals(operation, key.operation)
                && Objects.equals(keyDigest, key.keyDigest);
    }

    @Override
    public int hashCode() {
        return Objects.hash(requestScope, operation, keyDigest);
    }
}
