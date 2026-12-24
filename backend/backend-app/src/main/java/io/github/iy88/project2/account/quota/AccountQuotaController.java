package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.support.AccountLifecycleApi;
import io.github.iy88.project2.core.security.access.AccessLevel;
import io.github.iy88.project2.core.security.session.SessionAccess.Identity;
import io.github.iy88.project2.http.ApiAccess;
import io.github.iy88.project2.model.AdminUsageReader;
import java.time.Instant;
import java.util.UUID;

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
    private final AdminUsageReader usage;

    public AccountQuotaController(OwnAccountQuota quota, AdminUsageReader usage) {
        this.quota = quota;
        this.usage = usage;
    }

    @GetMapping
    @ApiAccess(minimum = AccessLevel.STUDENT)
    ResponseEntity<?> current(@RequestAttribute(ApiAccess.IDENTITY) Identity identity) {
        var response = ResponseEntity.ok().header(HttpHeaders.CACHE_CONTROL, "no-store");
        if (identity.accessLevel() == AccessLevel.ADMIN) {
            var totals = usage.read(identity.accountId());
            return response.body(new AdminView(identity.accountId(), "ADMIN_EXEMPT", "CREDIT",
                    totals.observedAt(), totals.fiveHour(), totals.sevenDay()));
        }
        return response.body(quota.get(identity.accountId()));
    }

    record AdminView(UUID accountId, String quotaMode, String costUnit, Instant observedAt,
            AdminUsageReader.Window fiveHour, AdminUsageReader.Window sevenDay) { }
}
