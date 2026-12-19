package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.quota.AccountQuotaViews.SelfView;
import io.github.iy88.project2.account.support.AccountLifecycleApi;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;

import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@AccountLifecycleApi
@RequestMapping("/api/v1/account/llm-quota")
public class AccountQuotaController {
    private final OwnAccountQuota quota;

    public AccountQuotaController(OwnAccountQuota quota) {
        this.quota = quota;
    }

    @GetMapping
    @ApiAccess(minimum = AccessLevel.STUDENT)
    ResponseEntity<SelfView> current(@RequestAttribute(ApiAccess.IDENTITY) Identity identity) {
        if (identity.accessLevel() == AccessLevel.ADMIN) {
            throw new AccountLifecycleFailure(403, "FORBIDDEN", "Permission denied.");
        }
        return ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(quota.get(identity.accountId()));
    }
}
