package io.github.iy88.project2.account.session;

import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import io.github.iy88.project2.account.testsupport.RuntimeTestProperties;


class AccountRateLimitSettingsTest {
    @Test
    void loadsIndependentLimitsAndWindows() {
        var environment = RuntimeTestProperties.environment()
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
    void rejectsMissingAndBlankLimits() {
        assertThatThrownBy(() -> AccountRateLimitSettings.from(new MockEnvironment()))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ACCOUNT_ENTRY_IP_LIMIT");
        assertThatThrownBy(() -> AccountRateLimitSettings.from(
                RuntimeTestProperties.environment().withProperty("ACCOUNT_ENTRY_IP_WINDOW", "")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("ACCOUNT_ENTRY_IP_WINDOW");
    }

    @Test
    void rejectsInvalidLimitsAndWindows() {
        assertThatThrownBy(() -> AccountRateLimitSettings.from(
                RuntimeTestProperties.environment().withProperty("ACCOUNT_LOGIN_IP_LIMIT", "1000001")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_LOGIN_IP", "1000000");
        assertThatThrownBy(() -> AccountRateLimitSettings.from(
                RuntimeTestProperties.environment().withProperty("ACCOUNT_LOGIN_IP_WINDOW", "PT0S")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("ACCOUNT_LOGIN_IP", "milliseconds");
    }
    @Test
    void requiresPositiveWholeMillisecondsRepresentableByRedis() {
        String key = "ACCOUNT_LOGIN_IP_WINDOW";
        var settings = AccountRateLimitSettings.from(RuntimeTestProperties.environment().withProperty(key, "PT0.001S"));
        assertThat(settings.rule(AccountRateLimitSettings.Bucket.LOGIN_IP).window()).isEqualTo(Duration.ofMillis(1));
        for (String invalid : new String[] {"PT0.000999999S", "PT0.0015S", "PT9223372036854776S"}) {
            assertThatThrownBy(() -> AccountRateLimitSettings.from(RuntimeTestProperties.environment().withProperty(key, invalid)))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("milliseconds");
        }
    }

}
