package io.github.iy88.project2.account.session;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

class AccountRateLimitSettingsTest {
    @Test
    void loadsIndependentLimitsAndWindows() {
        var environment = new MockEnvironment()
                .withProperty("ACCOUNT_ENTRY_IP_LIMIT", "500")
                .withProperty("ACCOUNT_ENTRY_IP_WINDOW", "PT2M")
                .withProperty("ACCOUNT_EMAIL_SEND_COOLDOWN_WINDOW", "PT90S");

        var settings = AccountRateLimitSettings.from(environment);

        assertThat(settings.rule(AccountRateLimitSettings.Bucket.ENTRY_IP))
                .isEqualTo(new AccountRateLimitSettings.Rule(500, Duration.ofMinutes(2)));
        assertThat(settings.seconds(AccountRateLimitSettings.Bucket.EMAIL_SEND_COOLDOWN)).isEqualTo(90);
        assertThat(settings.rule(AccountRateLimitSettings.Bucket.LOGIN_IP).maximum()).isEqualTo(300);
    }

    @Test
    void rejectsInvalidLimitsAndWindows() {
        assertThatThrownBy(() -> new AccountRateLimitSettings.Rule(0, Duration.ofMinutes(1)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AccountRateLimitSettings.Rule(1, Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> AccountRateLimitSettings.from(
                new MockEnvironment().withProperty("ACCOUNT_LOGIN_IP_LIMIT", "not-a-number")))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
