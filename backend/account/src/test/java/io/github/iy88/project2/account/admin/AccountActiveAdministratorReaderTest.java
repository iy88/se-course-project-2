package io.github.iy88.project2.account.admin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import io.github.iy88.project2.account.kernel.AccountLifecycleRepository;
import io.github.iy88.project2.notification.ActiveAdministratorReader;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class AccountActiveAdministratorReaderTest {
    private final AccountLifecycleRepository accounts = mock(AccountLifecycleRepository.class);
    private final AccountActiveAdministratorReader reader = new AccountActiveAdministratorReader(accounts);

    @Test
    void returnsDeduplicatedAdministratorSnapshotAndAllowsAnEmptySet() {
        UUID adminA = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
        UUID adminB = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
        when(accounts.activeAdministratorIds()).thenReturn(new LinkedHashSet<>(java.util.List.of(adminB, adminA, adminB)));
        assertThat(reader.listActiveAdministratorIds()).containsExactly(adminB, adminA);

        when(accounts.activeAdministratorIds()).thenReturn(Set.of());
        assertThat(reader.listActiveAdministratorIds()).isEmpty();
    }

    @Test
    void wrapsDirectoryReadFailuresInsteadOfReturningAnEmptySet() {
        when(accounts.activeAdministratorIds()).thenThrow(new IllegalStateException("db down"));
        assertThatThrownBy(reader::listActiveAdministratorIds)
                .isInstanceOf(ActiveAdministratorReader.Unavailable.class);
    }
}
