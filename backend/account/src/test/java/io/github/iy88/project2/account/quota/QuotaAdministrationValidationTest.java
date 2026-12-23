package io.github.iy88.project2.account.quota;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import io.github.iy88.project2.account.quota.AdminQuotaViews.Reset;
import io.github.iy88.project2.account.quota.AdminQuotaViews.SelectedAccount;

import java.math.BigDecimal;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class QuotaAdministrationValidationTest {
    private static final UUID ADMIN = UUID.fromString("00000000-0000-4000-8000-000000000401");
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-4000-8000-000000000402");

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final AccountQuotaService quotas = mock(AccountQuotaService.class);
    private final QuotaAdministration administration = new QuotaAdministration(jdbc, quotas);

    @Test
    void rejectsLegacyAccountIdsDuplicatesMissingEpochsAndOutOfRangeSelections() throws Exception {
        var legacy = new ObjectMapper().readValue(
                "{\"scope\":\"SELECTED\",\"accountIds\":[\"" + ACCOUNT
                        + "\"],\"expectedPolicyRevision\":1,\"reason\":\"reason\"}",
                Reset.class);
        assertInput(legacy, "selectedAccounts");
        assertInput(new Reset("SELECTED", List.of(new SelectedAccount(ACCOUNT, 1L),
                new SelectedAccount(ACCOUNT, 1L)), 1L, 1L, "reason"), "selectedAccounts");
        assertInput(new Reset("SELECTED", List.of(new SelectedAccount(ACCOUNT, null)),
                1L, 1L, "reason"), "selectedAccounts");
        assertInput(new Reset("SELECTED", List.of(new SelectedAccount(ACCOUNT, 0L)),
                1L, 1L, "reason"), "selectedAccounts");
        assertInput(new Reset("SELECTED", List.of(), 1L, 1L, "reason"), "selectedAccounts");
        assertInput(new Reset("SELECTED", List.of(new SelectedAccount(ACCOUNT, 1L)),
                1L, null, "reason"), "expectedGlobalResetEpoch");
        assertInput(new Reset("SELECTED", List.of(new SelectedAccount(ACCOUNT, 1L)),
                null, 1L, "reason"), "expectedPolicyRevision");
        assertInput(new Reset("SELECTED", List.of(new SelectedAccount(ACCOUNT, 1L)),
                1L, 1L, " "), "reason");
        assertInput(new Reset("SELECTED", List.of(new SelectedAccount(ACCOUNT, 1L)),
                1L, 1L, "reason", "RESET_ALL_USERS"), "confirmation");
        assertInput(new Reset("OTHER", null, 1L, 1L, "reason"), "scope");
        assertInput(new Reset("SELECTED", IntStream.range(0, 101)
                .mapToObj(index -> new SelectedAccount(UUID.nameUUIDFromBytes(("a" + index).getBytes()), 1L))
                .toList(), 1L, 1L, "reason"), "selectedAccounts");
        assertThatThrownBy(() -> administration.reset(ADMIN, null,
                new Reset("SELECTED", List.of(new SelectedAccount(ACCOUNT, 1L)), 1L, 1L, "reason")))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(422);
                    assertThat(failure.code()).isEqualTo("INPUT_INVALID");
                    assertThat(failure.details().get("fields")).isEqualTo(List.of("Idempotency-Key"));
                });
        verifyNoInteractions(jdbc, quotas);
    }

    @Test
    void allResetKeepsConfirmationContractAndRejectsSelectionBaselineFields() throws Exception {
        assertCode(new Reset("ALL", null, 2L, null, "reason", null), "QUOTA_RESET_CONFIRMATION_REQUIRED");
        assertCode(new Reset("ALL", null, 2L, null, "reason", "WRONG"), "QUOTA_RESET_CONFIRMATION_REQUIRED");
        assertCode(new Reset("ALL", null, 2L, null, " ", "RESET_ALL_USERS"), "QUOTA_RESET_CONFIRMATION_REQUIRED");
        assertInput(new Reset("ALL", List.of(new SelectedAccount(ACCOUNT, 1L)), 2L, 3L, "reason",
                "RESET_ALL_USERS"), "selectedAccounts");
        var legacyAll = new ObjectMapper().readValue(
                "{\"scope\":\"ALL\",\"accountIds\":[\"" + ACCOUNT
                        + "\"],\"expectedPolicyRevision\":2,\"reason\":\"reason\","
                        + "\"confirmation\":\"RESET_ALL_USERS\"}",
                Reset.class);
        assertInput(legacyAll, "accountIds");
        assertInput(new Reset("ALL", null, 2L, 3L, "reason", "RESET_ALL_USERS"),
                "expectedGlobalResetEpoch");
        verifyNoInteractions(jdbc, quotas);
    }

    private void assertInput(Reset input, String field) {
        assertThatThrownBy(() -> administration.reset(ADMIN, "key", input))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(422);
                    assertThat(failure.code()).isEqualTo("INPUT_INVALID");
                    assertThat(asStrings(failure.details().get("fields"))).contains(field);
                });
    }

    private void assertCode(Reset input, String code) {
        assertThatThrownBy(() -> administration.reset(ADMIN, "key", input))
                .isInstanceOfSatisfying(AccountLifecycleFailure.class, failure -> {
                    assertThat(failure.statusCode()).isEqualTo(422);
                    assertThat(failure.code()).isEqualTo(code);
                });
    }

    @Test
    void storedQuotaReceiptsRoundTripThroughTheCommandCodec() throws Exception {
        var mapper = new ObjectMapper();
        Map<UUID, Long> epochs = new LinkedHashMap<>();
        epochs.put(ACCOUNT, 2L);
        var selected = new AdminQuotaViews.ResetResult(UUID.randomUUID(), "SELECTED", 1, 1, epochs,
                "2026-12-19T00:00:00Z");
        assertThat(mapper.readValue(mapper.writeValueAsString(selected), AdminQuotaViews.ResetResult.class))
                .isEqualTo(selected);
        var all = new AdminQuotaViews.ResetResult(UUID.randomUUID(), "ALL", null, 2, null,
                "2026-12-19T00:00:00Z");
        assertThat(mapper.readValue(mapper.writeValueAsString(all), AdminQuotaViews.ResetResult.class))
                .isEqualTo(all);
        var policy = new AdminQuotaViews.Policy(2, BigDecimal.ONE, new BigDecimal("0.002"), "CREDIT", "p1", 2,
                "2026-12-19T00:00:00Z", new AdminQuotaViews.Editor(ADMIN, "Admin"), "ADMIN");
        var changed = new AdminQuotaViews.ChangeResult(policy, 2, "2026-12-19T00:00:00Z");
        assertThat(mapper.readValue(mapper.writeValueAsString(changed), AdminQuotaViews.ChangeResult.class))
                .isEqualTo(changed);
    }

    @SuppressWarnings("unchecked")
    private static List<String> asStrings(Object fields) {
        return (List<String>) fields;
    }
}
