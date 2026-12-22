package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.quota.AdminQuotaViews.ChangeResult;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Editor;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Policy;
import io.github.iy88.project2.account.quota.AdminQuotaViews.PolicyChange;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Reset;
import io.github.iy88.project2.account.quota.AdminQuotaViews.ResetResult;
import io.github.iy88.project2.account.quota.AdminQuotaViews.SelectedAccount;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class QuotaAdministration {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final JdbcTemplate jdbc;
    private final AccountQuotaService quotas;

    public QuotaAdministration(JdbcTemplate jdbc, AccountQuotaService quotas) {
        this.jdbc = jdbc;
        this.quotas = quotas;
    }

    @Transactional(readOnly = true)
    public Policy policy() {
        return project(quotas.currentPolicy().orElseThrow(AccountLifecycleFailure::unavailable));
    }

    private Policy project(QuotaPolicy current) {
        Editor editor = null;
        if (current.updatedBy() != null) {
            editor = jdbc.queryForObject("SELECT display_name FROM public.account WHERE id = ?",
                    (row, index) -> new Editor(current.updatedBy(), row.getString(1)), current.updatedBy());
        }
        return new Policy(current.configRevision(), current.sevenDayCostLimit(), current.fiveHourCostLimit(),
                current.costUnit(), current.pricingVersion(), current.globalResetEpoch(), current.updatedAt().toString(),
                editor, editor == null ? "BOOTSTRAP_ENV" : "ADMIN");
    }

    @Transactional
    public ChangeResult change(UUID actor, String key, PolicyChange input) {
        return execute(actor, "POLICY", key, input, ChangeResult.class, () -> {
            QuotaPolicySettings settings = settings(input);
            checkRevision(input.expectedRevision(), "UPDATE", "expectedRevision");
            Policy updated = project(quotas.updatePolicy(settings, input.expectedRevision(), actor, input.reason()));
            return new ChangeResult(updated, updated.globalResetEpoch(), updated.updatedAt());
        });
    }

    private static QuotaPolicySettings settings(PolicyChange input) {
        try {
            var settings = new QuotaPolicySettings(input.sevenDayCostLimit(), input.fiveHourCostLimit(),
                    input.pricingVersion());
            if (settings.sevenDayCostLimit().precision() > 32 || settings.fiveHourCostLimit().precision() > 32
                    || input.reason() == null || input.reason().isBlank()) {
                throw new IllegalArgumentException("Invalid policy");
            }
            return settings;
        } catch (IllegalArgumentException invalid) {
            throw new AccountLifecycleFailure(422, "QUOTA_LIMIT_INVALID", "Check the quota settings and reason.");
        }
    }

    @Transactional
    public ResetResult reset(UUID actor, String key, Reset input) {
        validate(input);
        return execute(actor, "RESET", key, input, ResetResult.class, () -> {
            boolean all = "ALL".equals(input.scope());
            QuotaPolicy policy = checkRevision(input.expectedPolicyRevision(), all ? "UPDATE" : "SHARE",
                    "expectedPolicyRevision");
            UUID resetId = UUID.randomUUID();
            if (all) {
                long epoch = quotas.resetAll(actor, input.reason(), resetId);
                return new ResetResult(resetId, input.scope(), null, epoch, null, effectiveAt(resetId));
            }
            Map<UUID, Long> expected = new LinkedHashMap<>();
            for (SelectedAccount account : input.selectedAccounts()) {
                expected.put(account.accountId(), account.expectedAccountResetEpoch());
            }
            int affected = quotas.resetAccounts(expected, input.expectedGlobalResetEpoch(), actor,
                    input.reason(), resetId);
            Map<UUID, Long> epochs = new LinkedHashMap<>();
            jdbc.query("""
                    SELECT account_id, new_account_reset_epoch FROM public.account_llm_quota_reset_event
                    WHERE batch_id = ? ORDER BY account_id
                    """, row -> { epochs.put(row.getObject(1, UUID.class), row.getLong(2)); }, resetId);
            return new ResetResult(resetId, input.scope(), affected, policy.globalResetEpoch(), epochs,
                    effectiveAt(resetId));
        });
    }

    private String effectiveAt(UUID id) {
        return jdbc.queryForObject("""
                SELECT occurred_at FROM public.account_llm_quota_reset_event
                WHERE reset_id = ? OR batch_id = ? LIMIT 1
                """, (row, index) -> row.getTimestamp(1).toInstant().toString(), id, id);
    }

    private static void validate(Reset input) {
        if (input == null) {
            throw AccountLifecycleFailure.input("scope");
        }
        if ("ALL".equals(input.scope())) {
            boolean reasonMissing = input.reason() == null || input.reason().isBlank();
            if (reasonMissing || !AdminQuotaViews.CONFIRM_RESET_ALL.equals(input.confirmation())) {
                throw new AccountLifecycleFailure(422, AdminQuotaViews.CODE_RESET_CONFIRMATION_REQUIRED,
                        "Confirm the reset and supply a reason.");
            }
            if (input.selectedAccounts() != null) {
                throw inputFailure(List.of("selectedAccounts"));
            }
            if (input.hasObsoleteAccountIds()) {
                throw inputFailure(List.of("accountIds"));
            }
            if (input.expectedGlobalResetEpoch() != null) {
                throw inputFailure(List.of("expectedGlobalResetEpoch"));
            }
            return;
        }
        List<String> errors = input.validationErrors();
        if (!errors.isEmpty()) {
            throw inputFailure(errors);
        }
    }

    private static AccountLifecycleFailure inputFailure(List<String> fields) {
        return new AccountLifecycleFailure(422, AdminQuotaViews.CODE_INPUT_INVALID,
                "Check the supplied fields.", Map.of("fields", List.copyOf(fields)));
    }

    private QuotaPolicy checkRevision(Long expected, String lock, String field) {
        if (expected == null || expected < 1) {
            throw AccountLifecycleFailure.input(field);
        }
        QuotaPolicy policy = quotas.lockPolicy(lock).orElseThrow(AccountLifecycleFailure::unavailable);
        if (policy.configRevision() != expected) {
            throw new AccountLifecycleFailure(409, "QUOTA_POLICY_REVISION_CONFLICT", "Refresh the quota policy.",
                    Map.of("currentRevision", policy.configRevision()));
        }
        return policy;
    }

    private <T> T execute(UUID actor, String operation, String key, Object input, Class<T> type, Supplier<T> write) {
        if (key == null || key.isBlank() || key.length() > 128) {
            throw AccountLifecycleFailure.input("Idempotency-Key");
        }
        String digest = digest(input);
        // Serialize the same command across instances, including shared-lock selected resets.
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", row -> null,
                "account.quota:" + actor + ":" + operation + ":" + key);
        try {
            var history = jdbc.query("""
                    SELECT request_digest, response_body FROM public.account_llm_quota_command
                    WHERE actor_id = ? AND operation = ? AND idempotency_key = ?
                    """, (row, index) -> new Replay(row.getString(1), row.getString(2)), actor, operation, key);
            if (!history.isEmpty()) {
                Replay replay = history.getFirst();
                if (!replay.digest().equals(digest)) {
                    throw new AccountLifecycleFailure(409, "IDEMPOTENCY_CONFLICT", "Use a new idempotency key.");
                }
                return JSON.readValue(replay.body(), type);
            }
            T result = write.get();
            jdbc.update("""
                    INSERT INTO public.account_llm_quota_command
                    (actor_id, operation, idempotency_key, request_digest, response_body) VALUES (?, ?, ?, ?, ?)
                    """, actor, operation, key, digest, JSON.writeValueAsString(result));
            return result;
        } catch (JsonProcessingException invalid) {
            throw new IllegalStateException("Cannot persist quota command", invalid);
        }
    }

    private static String digest(Object input) {
        if (input instanceof Reset reset) {
            return reset.idempotencyFingerprint();
        }
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(JSON.writeValueAsString(input).getBytes(StandardCharsets.UTF_8)));
        } catch (JsonProcessingException | NoSuchAlgorithmException invalid) {
            throw new IllegalStateException("Cannot fingerprint quota command", invalid);
        }
    }

    private record Replay(String digest, String body) {}
}
