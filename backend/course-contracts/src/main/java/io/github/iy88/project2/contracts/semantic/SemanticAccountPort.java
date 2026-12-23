package io.github.iy88.project2.contracts.semantic;

import java.util.Collection;
import java.util.Set;
import java.util.UUID;

public interface SemanticAccountPort {
    Set<UUID> eligibleAccounts(Collection<UUID> accountIds);
}
