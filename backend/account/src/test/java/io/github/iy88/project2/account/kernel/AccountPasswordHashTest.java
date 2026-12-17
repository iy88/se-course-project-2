package io.github.iy88.project2.account.kernel;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class AccountPasswordHashTest {

    @Test
    void verifiesTheOriginalPasswordWithFreshSaltsAndRejectsMalformedValues() {
        char[] password = "correct horse battery staple".toCharArray();
        String first = AccountPasswordHash.encode(password);
        String second = AccountPasswordHash.encode(password);

        assertThat(first).isNotEqualTo(second);
        assertThat(AccountPasswordHash.matches(password, first)).isTrue();
        assertThat(AccountPasswordHash.matches(password, second)).isTrue();
        assertThat(AccountPasswordHash.matches("correct horse battery stapl".toCharArray(), first)).isFalse();
        assertThat(AccountPasswordHash.matches("Correct horse battery staple".toCharArray(), first)).isFalse();
        assertThat(AccountPasswordHash.matches(null, first)).isFalse();
        assertThat(AccountPasswordHash.matches(password, null)).isFalse();
        assertThat(AccountPasswordHash.matches(password, "pbkdf2-sha256$210000$not-base64$not-base64"))
                .isFalse();
        assertThat(AccountPasswordHash.matches(password, "unknown$format")).isFalse();
    }
}
