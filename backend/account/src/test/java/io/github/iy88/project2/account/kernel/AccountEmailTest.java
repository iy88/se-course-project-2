package io.github.iy88.project2.account.kernel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

import org.junit.jupiter.api.Test;

class AccountEmailTest {

    @Test
    void normalizesSurroundingWhitespaceAndCaseWithRootLocale() {
        assertThat(AccountEmail.normalize("  Student@Example.TEST  ")).isEqualTo("student@example.test");
        assertThat(AccountEmail.normalize("I@EXAMPLE.TEST")).isEqualTo("i@example.test");
    }

    @Test
    void acceptsAValidNormalizedEmail() {
        assertThat(AccountEmail.requireNormalized("  Student@Example.Test ")).isEqualTo("student@example.test");
    }

    @Test
    void rejectsValuesThatAreNotAnEmailAddress() {
        assertThatIllegalArgumentException().isThrownBy(() -> AccountEmail.requireNormalized("student"));
        assertThatIllegalArgumentException().isThrownBy(() -> AccountEmail.requireNormalized("student@example"));
        assertThatIllegalArgumentException().isThrownBy(() -> AccountEmail.requireNormalized(" student @example.test "));
    }

    @Test
    void rejectsAddressesLongerThanTheDatabaseLimit() {
        String tooLong = "a".repeat(244) + "@example.test";
        assertThat(tooLong).hasSize(257);
        assertThatIllegalArgumentException().isThrownBy(() -> AccountEmail.requireNormalized(tooLong));
    }
}
