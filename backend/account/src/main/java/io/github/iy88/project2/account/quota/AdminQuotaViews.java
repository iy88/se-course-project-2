package io.github.iy88.project2.account.quota;

import io.github.iy88.project2.account.kernel.AccountLifecycleViews.AdminWindow;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

public final class AdminQuotaViews {
    private AdminQuotaViews() {}

    public static final String CODE_POLICY_REVISION_CONFLICT = "QUOTA_POLICY_REVISION_CONFLICT";
    public static final String CODE_ACCOUNT_SELECTION_STALE = "ACCOUNT_SELECTION_STALE";
    public static final String CODE_RESET_CONFIRMATION_REQUIRED = "QUOTA_RESET_CONFIRMATION_REQUIRED";
    public static final String CODE_INPUT_INVALID = "INPUT_INVALID";
    public static final String CODE_IDEMPOTENCY_CONFLICT = "IDEMPOTENCY_CONFLICT";
    public static final String CODE_QUOTA_LIMIT_INVALID = "QUOTA_LIMIT_INVALID";
    public static final String CONFIRM_RESET_ALL = "RESET_ALL_USERS";

    public record Editor(UUID accountId, String displayName) {}

    public record Policy(long revision, BigDecimal sevenDayCostLimit, BigDecimal fiveHourCostLimit,
            String costUnit, String pricingVersion, long globalResetEpoch, String updatedAt,
            Editor updatedBy, String source) {}

    public record PolicyChange(BigDecimal sevenDayCostLimit, BigDecimal fiveHourCostLimit,
            Long expectedRevision, String reason) {
        @JsonAnySetter
        public void rejectUnknownField(String field, Object value) {
            throw new IllegalArgumentException("Unexpected quota policy field");
        }
    }

    public record ChangeResult(Policy policy, long globalResetEpoch, String effectiveAt) {}

    public record SelectedAccount(UUID accountId, Long expectedAccountResetEpoch) {
        public SelectedAccount(UUID accountId, long expectedAccountResetEpoch) {
            this(accountId, Long.valueOf(expectedAccountResetEpoch));
        }
    }

    /**
     * A-32 reset request. SELECTED carries frozen account/reset-epoch pairs plus policy and global
     * baselines; ALL keeps the explicit confirmation flow. The obsolete {@code accountIds} field is
     * retained only so D7 validation can reject that wire shape explicitly.
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public static final class Reset {
        private final String scope;
        private final List<SelectedAccount> selectedAccounts;
        private final List<UUID> accountIds;
        private final Long expectedPolicyRevision;
        private final Long expectedGlobalResetEpoch;
        private final String reason;
        private final String confirmation;

        @JsonCreator
        public Reset(@JsonProperty("scope") String scope,
                @JsonProperty("selectedAccounts") List<SelectedAccount> selectedAccounts,
                @JsonProperty("accountIds") List<UUID> accountIds,
                @JsonProperty("expectedPolicyRevision") Long expectedPolicyRevision,
                @JsonProperty("expectedGlobalResetEpoch") Long expectedGlobalResetEpoch,
                @JsonProperty("reason") String reason,
                @JsonProperty("confirmation") String confirmation) {
            this.scope = scope;
            this.selectedAccounts = selectedAccounts == null ? null : List.copyOf(selectedAccounts);
            this.accountIds = accountIds == null ? null : List.copyOf(accountIds);
            this.expectedPolicyRevision = expectedPolicyRevision;
            this.expectedGlobalResetEpoch = expectedGlobalResetEpoch;
            this.reason = reason;
            this.confirmation = confirmation;
        }

        public Reset(String scope, List<SelectedAccount> selectedAccounts,
                Long expectedPolicyRevision, Long expectedGlobalResetEpoch, String reason) {
            this(scope, selectedAccounts, null, expectedPolicyRevision, expectedGlobalResetEpoch,
                    reason, null);
        }

        public Reset(String scope, List<SelectedAccount> selectedAccounts,
                Long expectedPolicyRevision, Long expectedGlobalResetEpoch, String reason,
                String confirmation) {
            this(scope, selectedAccounts, null, expectedPolicyRevision, expectedGlobalResetEpoch,
                    reason, confirmation);
        }

        @JsonProperty("scope")
        public String scope() {
            return scope;
        }

        @JsonProperty("selectedAccounts")
        public List<SelectedAccount> selectedAccounts() {
            return selectedAccounts;
        }

        @JsonIgnore
        public boolean hasObsoleteAccountIds() {
            return accountIds != null;
        }

        @JsonProperty("expectedPolicyRevision")
        public Long expectedPolicyRevision() {
            return expectedPolicyRevision;
        }

        @JsonProperty("expectedGlobalResetEpoch")
        public Long expectedGlobalResetEpoch() {
            return expectedGlobalResetEpoch;
        }

        @JsonProperty("reason")
        public String reason() {
            return reason;
        }

        @JsonProperty("confirmation")
        public String confirmation() {
            return confirmation;
        }

        @JsonIgnore
        public List<UUID> selectedAccountIds() {
            if (selectedAccounts == null) {
                return List.of();
            }
            return selectedAccounts.stream().map(SelectedAccount::accountId).filter(Objects::nonNull)
                    .toList();
        }

        /** D7 input validation; returns offending field names without mutating any state. */
        @JsonIgnore
        public List<String> validationErrors() {
            List<String> errors = new ArrayList<>();
            validateBaseline(errors);
            if ("SELECTED".equals(scope)) {
                validateSelected(errors);
            } else if ("ALL".equals(scope)) {
                validateAll(errors);
            } else {
                errors.add("scope");
            }
            return List.copyOf(errors);
        }

        private void validateBaseline(List<String> errors) {
            if (reason == null || reason.isBlank()) {
                errors.add("reason");
            }
            if (expectedPolicyRevision == null || expectedPolicyRevision < 1) {
                errors.add("expectedPolicyRevision");
            }
        }

        private void validateSelected(List<String> errors) {
            if (confirmation != null) {
                errors.add("confirmation");
            }
            if (accountIds != null) {
                errors.add("accountIds");
            }
            if (selectedAccounts == null) {
                errors.add("selectedAccounts");
            }
            if (expectedGlobalResetEpoch == null || expectedGlobalResetEpoch < 1) {
                errors.add("expectedGlobalResetEpoch");
            }
            if (selectedAccounts != null) {
                validateSelection(errors);
            }
        }

        private void validateSelection(List<String> errors) {
            if (selectedAccounts.isEmpty() || selectedAccounts.size() > 100) {
                errors.add("selectedAccounts");
            }
            Set<UUID> seen = new HashSet<>();
            for (SelectedAccount account : selectedAccounts) {
                if (account == null || account.accountId() == null
                        || !seen.add(account.accountId())
                        || account.expectedAccountResetEpoch() == null
                        || account.expectedAccountResetEpoch() < 1) {
                    errors.add("selectedAccounts");
                    break;
                }
            }
        }

        private void validateAll(List<String> errors) {
            if (selectedAccounts != null) {
                errors.add("selectedAccounts");
            }
            if (accountIds != null) {
                errors.add("accountIds");
            }
            if (!CONFIRM_RESET_ALL.equals(confirmation)) {
                errors.add("confirmation");
            }
        }

        /** Canonical idempotency material: sorted account/epoch pairs plus scope and baselines. */
        @JsonIgnore
        public String canonicalIdempotencyInput() {
            StringBuilder material = new StringBuilder();
            material.append("scope=").append(lengthPrefixed(scope));
            material.append("\npolicyRevision=").append(expectedPolicyRevision);
            material.append("\nglobalResetEpoch=").append(expectedGlobalResetEpoch);
            material.append("\nreason=").append(lengthPrefixed(reason));
            if ("SELECTED".equals(scope)) {
                List<SelectedAccount> sorted = new ArrayList<>();
                if (selectedAccounts != null) {
                    sorted.addAll(selectedAccounts);
                }
                sorted.sort(Comparator.comparing(SelectedAccount::accountId,
                                Comparator.nullsFirst(UUID::compareTo))
                        .thenComparing(SelectedAccount::expectedAccountResetEpoch,
                                Comparator.nullsFirst(Long::compareTo)));
                for (SelectedAccount account : sorted) {
                    material.append("\naccount=").append(account.accountId())
                            .append(':').append(account.expectedAccountResetEpoch());
                }
            }
            return material.toString();
        }

        @JsonIgnore
        public String idempotencyFingerprint() {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(canonicalIdempotencyInput().getBytes(StandardCharsets.UTF_8)));
            } catch (NoSuchAlgorithmException missing) {
                throw new IllegalStateException("SHA-256 is unavailable", missing);
            }
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Reset reset)) {
                return false;
            }
            return Objects.equals(scope, reset.scope)
                    && Objects.equals(selectedAccounts, reset.selectedAccounts)
                    && Objects.equals(accountIds, reset.accountIds)
                    && Objects.equals(expectedPolicyRevision, reset.expectedPolicyRevision)
                    && Objects.equals(expectedGlobalResetEpoch, reset.expectedGlobalResetEpoch)
                    && Objects.equals(reason, reset.reason)
                    && Objects.equals(confirmation, reset.confirmation);
        }

        @Override
        public int hashCode() {
            return Objects.hash(scope, selectedAccounts, accountIds, expectedPolicyRevision,
                    expectedGlobalResetEpoch, reason, confirmation);
        }

        @Override
        public String toString() {
            return "Reset[scope=" + scope + ", selectedAccounts=" + selectedAccounts
                    + ", expectedPolicyRevision=" + expectedPolicyRevision
                    + ", expectedGlobalResetEpoch=" + expectedGlobalResetEpoch + "]";
        }

        private static String lengthPrefixed(String value) {
            String safe = value == null ? "-" : value;
            return safe.length() + ":" + safe;
        }
    }

    public record ResetResult(UUID resetId, String scope, Integer affectedAccounts, long globalResetEpoch,
            Map<UUID, Long> accountResetEpochs, String effectiveAt) {}

    public record RecentReset(UUID resetId, String scope, UUID actorId, String reason, Instant effectiveAt) {}

    public record RawUsage(Long inputTokens, Long outputTokens, Long totalTokens, Long imageInputs,
            Long embeddingTokens, Long rerankQueries, Long rerankDocuments, long attempts, long unknownUsageAttempts) {}

    public record StageUsage(String stage, long attempts, BigDecimal settledCost, RawUsage rawUsage) {}

    public record ModelUsage(String modelId, String pricingVersion, long attempts, BigDecimal settledCost,
            RawUsage rawUsage) {}

    public record Detail(UUID accountId, String quotaMode, long policyRevision, long globalResetEpoch,
            long accountResetEpoch, long rowVersion, AdminWindow sevenDay, AdminWindow fiveHour, RawUsage rawUsage,
            List<StageUsage> usageByStage, List<ModelUsage> usageByModel, BigDecimal debtCost,
            Instant lastConsumedAt, List<RecentReset> recentResets) {}
}
