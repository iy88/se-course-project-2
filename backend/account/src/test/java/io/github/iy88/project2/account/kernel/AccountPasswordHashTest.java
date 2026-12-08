package io.github.iy88.project2.account.kernel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import org.junit.jupiter.api.Test;

class AccountPasswordHashTest {

    @Test
    void verifiesTheOriginalPasswordOnly() {
        char[] password = "correct horse battery staple".toCharArray();
        String encoded = AccountPasswordHash.encode(password);

        assertThat(AccountPasswordHash.matches("correct horse battery staple".toCharArray(), encoded)).isTrue();
        assertThat(AccountPasswordHash.matches("correct horse battery stapl".toCharArray(), encoded)).isFalse();
        assertThat(AccountPasswordHash.matches("Correct horse battery staple".toCharArray(), encoded)).isFalse();
        assertThat(AccountPasswordHash.matches(" correct horse battery staple".toCharArray(), encoded)).isFalse();
    }

    @Test
    void usesAFreshSaltForEachEncoding() {
        char[] password = "same password".toCharArray();

        String first = AccountPasswordHash.encode(password);
        String second = AccountPasswordHash.encode(password);

        assertThat(first).isNotEqualTo(second);
        assertThat(AccountPasswordHash.matches(password, first)).isTrue();
        assertThat(AccountPasswordHash.matches(password, second)).isTrue();
    }

    @Test
    void rejectsMalformedOrMissingStoredValues() {
        char[] password = "password".toCharArray();

        assertThat(AccountPasswordHash.matches(password, null)).isFalse();
        assertThat(AccountPasswordHash.matches(null, AccountPasswordHash.encode(password))).isFalse();
        assertThat(AccountPasswordHash.matches(password, "")).isFalse();
        assertThat(AccountPasswordHash.matches(password, "pbkdf2-sha256$210000$not-base64$not-base64")).isFalse();
        assertThat(AccountPasswordHash.matches(password, "pbkdf2-sha256$210000$AAAA")).isFalse();
        assertThatCode(() -> AccountPasswordHash.matches(password, "unknown$format")).doesNotThrowAnyException();
    }
}
