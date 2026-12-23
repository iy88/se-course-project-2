package io.github.iy88.project2.account.quota;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.core.JsonGenerator;
import io.github.iy88.project2.account.kernel.AccountLifecycleViews;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class QuotaContractFreezeTest {
    private final ObjectMapper mapper = mapper();

    private static ObjectMapper mapper() {
        SimpleModule module = new SimpleModule();
        module.addSerializer(Instant.class, new JsonSerializer<>() {
            @Override
            public void serialize(Instant value, JsonGenerator generator,
                    SerializerProvider serializers) throws java.io.IOException {
                generator.writeString(value.toString());
            }
        });
        return new ObjectMapper().registerModule(module);
    }

    @Test
    void selectedResetBindsFrozenSelectionAndSerializesD7Fields() throws Exception {
        UUID first = UUID.fromString("10000000-0000-4000-8000-000000000001");
        UUID second = UUID.fromString("10000000-0000-4000-8000-000000000002");
        String json = "{\"scope\":\"SELECTED\",\"selectedAccounts\":["
                + "{\"accountId\":\"" + first + "\",\"expectedAccountResetEpoch\":2},"
                + "{\"accountId\":\"" + second + "\",\"expectedAccountResetEpoch\":5}],"
                + "\"expectedPolicyRevision\":3,\"expectedGlobalResetEpoch\":8,"
                + "\"reason\":\"教学额度调整\"}";
        AdminQuotaViews.Reset reset = mapper.readValue(json, AdminQuotaViews.Reset.class);
        assertThat(reset.scope()).isEqualTo("SELECTED");
        assertThat(reset.selectedAccounts()).containsExactly(
                new AdminQuotaViews.SelectedAccount(first, 2L),
                new AdminQuotaViews.SelectedAccount(second, 5L));
        assertThat(reset.expectedPolicyRevision()).isEqualTo(3L);
        assertThat(reset.expectedGlobalResetEpoch()).isEqualTo(8L);
        assertThat(reset.reason()).isEqualTo("教学额度调整");
        assertThat(reset.validationErrors()).isEmpty();

        JsonNode out = mapper.readTree(mapper.writeValueAsString(reset));
        assertThat(out.get("scope").asText()).isEqualTo("SELECTED");
        assertThat(out.get("selectedAccounts").size()).isEqualTo(2);
        assertThat(out.has("accountIds")).isFalse();
        assertThat(out.has("confirmation")).isFalse();
        assertThat(out.get("expectedGlobalResetEpoch").asLong()).isEqualTo(8L);
    }

    @Test
    void allResetKeepsExplicitConfirmation() throws Exception {
        AdminQuotaViews.Reset all = new AdminQuotaViews.Reset("ALL", null, 3L, null, "all", "RESET_ALL_USERS");
        assertThat(all.scope()).isEqualTo("ALL");
        assertThat(all.confirmation()).isEqualTo("RESET_ALL_USERS");
        assertThat(all.selectedAccounts()).isNull();
        assertThat(all.expectedPolicyRevision()).isEqualTo(3L);
        JsonNode json = mapper.readTree(mapper.writeValueAsString(all));
        assertThat(json.get("confirmation").asText()).isEqualTo("RESET_ALL_USERS");
        assertThat(json.has("selectedAccounts")).isFalse();
    }

    @Test
    void validationRejectsMissingEpochDuplicateIdsLegacyShapeAndMalformedAll() throws Exception {
        UUID account = UUID.randomUUID();
        AdminQuotaViews.Reset oldShape = mapper.readValue(
                "{\"scope\":\"SELECTED\",\"accountIds\":[\"" + account
                        + "\"],\"expectedPolicyRevision\":1,\"reason\":\"r\"}",
                AdminQuotaViews.Reset.class);
        assertThat(oldShape.validationErrors()).contains("selectedAccounts");

        AdminQuotaViews.Reset missingEpoch = new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(account, null)), 1L, 2L, "r");
        assertThat(missingEpoch.validationErrors()).contains("selectedAccounts");

        AdminQuotaViews.Reset duplicate = new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(account, 1L),
                        new AdminQuotaViews.SelectedAccount(account, 2L)), 1L, 2L, "r");
        assertThat(duplicate.validationErrors()).contains("selectedAccounts");

        AdminQuotaViews.Reset missingGlobal = new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(account, 1L)), 1L, null, "r");
        assertThat(missingGlobal.validationErrors()).contains("expectedGlobalResetEpoch");

        AdminQuotaViews.Reset tooMany = new AdminQuotaViews.Reset("SELECTED",
                java.util.stream.IntStream.range(0, 101)
                        .mapToObj(i -> new AdminQuotaViews.SelectedAccount(
                                UUID.nameUUIDFromBytes(("a" + i).getBytes()), 1L))
                        .toList(), 1L, 2L, "r");
        assertThat(tooMany.validationErrors()).contains("selectedAccounts");

        AdminQuotaViews.Reset badAll = new AdminQuotaViews.Reset("ALL",
                List.<AdminQuotaViews.SelectedAccount>of(), 1L, 2L, "r", null);
        assertThat(badAll.validationErrors()).contains("confirmation", "selectedAccounts");
    }

    @Test
    void idempotencyFingerprintSortsPairsAndCoversAllBaselineFields() {
        UUID first = UUID.fromString("10000000-0000-4000-8000-000000000001");
        UUID second = UUID.fromString("10000000-0000-4000-8000-000000000002");
        AdminQuotaViews.Reset a = new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(second, 5L),
                        new AdminQuotaViews.SelectedAccount(first, 2L)), 3L, 8L, "reason");
        AdminQuotaViews.Reset b = new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(first, 2L),
                        new AdminQuotaViews.SelectedAccount(second, 5L)), 3L, 8L, "reason");
        assertThat(a.idempotencyFingerprint()).hasSize(64)
                .isEqualTo(b.idempotencyFingerprint());
        assertThat(a.idempotencyFingerprint()).isNotEqualTo(new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(first, 2L),
                        new AdminQuotaViews.SelectedAccount(second, 6L)), 3L, 8L, "reason")
                .idempotencyFingerprint());
        assertThat(a.idempotencyFingerprint()).isNotEqualTo(new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(second, 5L),
                        new AdminQuotaViews.SelectedAccount(first, 2L)), 4L, 8L, "reason")
                .idempotencyFingerprint());
        assertThat(a.idempotencyFingerprint()).isNotEqualTo(new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(second, 5L),
                        new AdminQuotaViews.SelectedAccount(first, 2L)), 3L, 9L, "reason")
                .idempotencyFingerprint());
        assertThat(a.idempotencyFingerprint()).isNotEqualTo(new AdminQuotaViews.Reset("SELECTED",
                List.of(new AdminQuotaViews.SelectedAccount(second, 5L),
                        new AdminQuotaViews.SelectedAccount(first, 2L)), 3L, 8L, "other")
                .idempotencyFingerprint());
        assertThat(a.idempotencyFingerprint()).isNotEqualTo(new AdminQuotaViews.Reset("ALL", null,
                3L, 8L, "reason", "RESET_ALL_USERS").idempotencyFingerprint());
    }

    @Test
    void adminReadViewsExposePolicyRevisionGlobalEpochAndEffectiveAccountEpoch() throws Exception {
        Instant now = Instant.parse("2026-12-19T00:00:00Z");
        AccountLifecycleViews.AdminWindow window = new AccountLifecycleViews.AdminWindow(
                new BigDecimal("100"), new BigDecimal("10"), new BigDecimal("5"),
                new BigDecimal("85"), now, now.plusSeconds(3600), "ACTIVE");
        AccountLifecycleViews.QuotaSummary summary = new AccountLifecycleViews.QuotaSummary(
                "STUDENT_OR_TEACHER", AccountLifecycleViews.QuotaState.ACTIVE, window, window, now,
                8L, 4L, 2L);
        assertThat(summary.policyRevision()).isEqualTo(8L);
        assertThat(summary.globalResetEpoch()).isEqualTo(4L);
        assertThat(summary.accountResetEpoch()).isEqualTo(2L);
        UUID accountId = UUID.randomUUID();
        AccountLifecycleViews.AdminAccount account = new AccountLifecycleViews.AdminAccount(
                accountId, "s@example.test", "学生", Role.STUDENT,
                TeacherQualificationStatus.NONE, AccountStatus.ENABLED, "STUDENT", false, 1L, now, now,
                summary, 8L, 4L, 2L);
        assertThat(account.quotaSummary().policyRevision()).isEqualTo(8L);
        assertThat(account.policyRevision()).isEqualTo(8L);
        assertThat(account.globalResetEpoch()).isEqualTo(4L);
        assertThat(account.accountResetEpoch()).isEqualTo(2L);
        JsonNode json = mapper.readTree(mapper.writeValueAsString(account));
        assertThat(json.at("/quotaSummary/policyRevision").asLong()).isEqualTo(8L);
        assertThat(json.at("/quotaSummary/globalResetEpoch").asLong()).isEqualTo(4L);
        assertThat(json.at("/quotaSummary/accountResetEpoch").asLong()).isEqualTo(2L);
        assertThat(json.at("/policyRevision").asLong()).isEqualTo(8L);
        assertThat(json.at("/globalResetEpoch").asLong()).isEqualTo(4L);
        assertThat(json.at("/accountResetEpoch").asLong()).isEqualTo(2L);
    }

    @Test
    void d7ErrorCodesAreFrozen() {
        assertThat(AdminQuotaViews.CODE_POLICY_REVISION_CONFLICT)
                .isEqualTo("QUOTA_POLICY_REVISION_CONFLICT");
        assertThat(AdminQuotaViews.CODE_ACCOUNT_SELECTION_STALE)
                .isEqualTo("ACCOUNT_SELECTION_STALE");
        assertThat(AdminQuotaViews.CODE_RESET_CONFIRMATION_REQUIRED)
                .isEqualTo("QUOTA_RESET_CONFIRMATION_REQUIRED");
        assertThat(AdminQuotaViews.CODE_INPUT_INVALID).isEqualTo("INPUT_INVALID");
        assertThat(AdminQuotaViews.CODE_IDEMPOTENCY_CONFLICT).isEqualTo("IDEMPOTENCY_CONFLICT");
    }
}
