package io.github.iy88.project2.account.verification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class AccountVerificationSettingsTest {
    @Test
    void parsesIndependentIsoDurationsForInvitationsAndEmailVerification() {
        var settings = AccountVerificationSettings.parse("P1D", "PT15M", "P2D");

        assertThat(settings.invitationTtl()).isEqualTo(Duration.ofDays(1));
        assertThat(settings.emailVerificationTtl()).isEqualTo(Duration.ofMinutes(15));
        assertThat(settings.expiredVerificationRetention()).isEqualTo(Duration.ofDays(2));
    }

    @Test
    void rejectsInvalidOrNonPositiveDurations() {
        assertThatThrownBy(() -> AccountVerificationSettings.parse("one day", "PT10M", "P1D"))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AccountVerificationSettings(Duration.ZERO, Duration.ofMinutes(10),
                Duration.ofDays(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AccountVerificationSettings(Duration.ofDays(1), Duration.ofSeconds(-1),
                Duration.ofDays(1))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AccountVerificationSettings(Duration.ofDays(1), Duration.ofMinutes(10),
                Duration.ZERO)).isInstanceOf(IllegalArgumentException.class);
    }
}
