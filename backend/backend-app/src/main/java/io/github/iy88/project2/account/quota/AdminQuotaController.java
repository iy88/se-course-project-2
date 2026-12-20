package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.quota.AdminQuotaViews.ChangeResult;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Detail;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Policy;
import io.github.iy88.project2.account.quota.AdminQuotaViews.PolicyChange;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Reset;
import io.github.iy88.project2.account.quota.AdminQuotaViews.ResetResult;
import io.github.iy88.project2.account.support.AccountLifecycleApi;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;

import java.util.UUID;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@AccountLifecycleApi
@ApiAccess(minimum = AccessLevel.ADMIN)
@RequestMapping("/api/v1/admin")
public class AdminQuotaController {
    private final AdminQuotaDetail details;
    private final QuotaAdministration administration;

    public AdminQuotaController(AdminQuotaDetail details, QuotaAdministration administration) {
        this.details = details;
        this.administration = administration;
    }

    @GetMapping("/accounts/{accountId}/llm-quota")
    ResponseEntity<Detail> get(@PathVariable UUID accountId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(details.get(accountId));
    }

    @GetMapping("/llm-quota-policy")
    ResponseEntity<Policy> policy() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(administration.policy());
    }

    @PutMapping("/llm-quota-policy")
    ChangeResult update(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody PolicyChange input) {
        return administration.change(identity.accountId(), key, input);
    }

    @PostMapping("/llm-quota-resets")
    ResetResult reset(@RequestAttribute(ApiAccess.IDENTITY) Identity identity,
            @RequestHeader(value = "Idempotency-Key", required = false) String key, @RequestBody Reset input) {
        return administration.reset(identity.accountId(), key, input);
    }
}
