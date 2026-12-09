package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity;
import io.github.iy88.project2.http.ApiFailure;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public final class AccountIdentityProvider {
    private final ObjectProvider<AccountSessionIdentity> identities;

    public AccountIdentityProvider(ObjectProvider<AccountSessionIdentity> identities) {
        this.identities = identities;
    }

    public AccountSessionIdentity requireAvailable() {
        var identity = identities.getIfAvailable();
        if (identity == null) {
            throw new ApiFailure(HttpStatus.SERVICE_UNAVAILABLE, "DEPENDENCY_UNAVAILABLE",
                    "Account service is temporarily unavailable.");
        }
        return identity;
    }
}
