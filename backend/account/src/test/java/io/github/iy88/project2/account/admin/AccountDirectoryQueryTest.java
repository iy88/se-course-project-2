package io.github.iy88.project2.account.admin;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import io.github.iy88.project2.account.kernel.AccountLifecycleFailure;
import org.junit.jupiter.api.Test;

class AccountDirectoryQueryTest {
    @Test
    void validatesNormalizedDirectoryQueryBeforeSearching() {
        var repository = mock(AdminAccountRepository.class);
        var service = new AccountAdministration(null, repository, null, null, null, null);
        for (String invalid : new String[]{" 李 ", "a", "𠮷", "a".repeat(255)}) {
            assertThatThrownBy(() -> service.search(invalid, null, null, null, null))
                    .isInstanceOf(AccountLifecycleFailure.class);
        }
        verifyNoInteractions(repository);
        for (String valid : new String[]{"𠮷田", "a".repeat(254)}) {
            service.search(valid, null, null, null, null);
            verify(repository).search(new AdminAccountRepository.Search(valid, null, null, null, null, null), null);
        }
    }
}
