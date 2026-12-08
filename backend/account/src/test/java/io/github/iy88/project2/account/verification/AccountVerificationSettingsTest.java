package io.github.iy88.project2.account.verification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class AccountVerificationSettingsTest {
    @Test
    void parsesIndependentIsoDurationsForInvitationsAndEmailVerification() {
        var settings = AccountVerificationSettings.parse("P1D", "PT15M");

        assertThat(settings.invitationTtl()).isEqualTo(Duration.ofDays(1));
        assertThat(settings.emailVerificationTtl()).isEqualTo(Duration.ofMinutes(15));
    }

    @Test
    void rejectsInvalidOrNonPositiveDurations() {
        assertThatThrownBy(() -> AccountVerificationSettings.parse("one day", "PT10M"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AccountVerificationSettings(Duration.ZERO, Duration.ofMinutes(10)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AccountVerificationSettings(Duration.ofDays(1), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
