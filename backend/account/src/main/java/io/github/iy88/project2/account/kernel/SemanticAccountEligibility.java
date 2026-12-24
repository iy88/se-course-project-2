package io.github.iy88.project2.account.kernel;

import io.github.iy88.project2.account.kernel.AccountSessionIdentity.AccountStatus;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.Role;
import io.github.iy88.project2.account.kernel.AccountSessionIdentity.TeacherQualificationStatus;
import io.github.iy88.project2.contracts.semantic.SemanticAccountPort;
import io.github.iy88.project2.core.security.access.AccessLevel;
import jakarta.persistence.EntityManager;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class SemanticAccountEligibility implements SemanticAccountPort {
    private final EntityManager em;

    public SemanticAccountEligibility(EntityManager em) {
        this.em = em;
    }

    @Override
    @Transactional(readOnly = true)
    public Set<UUID> eligibleAccounts(Collection<UUID> accountIds) {
        if (accountIds.isEmpty()) {
            return Set.of();
        }
        return em.createQuery("""
                SELECT new io.github.iy88.project2.account.kernel.SemanticAccountEligibility$CapabilityRow(
                    a.id, a.role, a.teacherQualificationStatus)
                FROM AccountEntity a WHERE a.id IN :accountIds AND a.accountStatus = :accountStatus
                """, CapabilityRow.class).setParameter("accountIds", accountIds)
                .setParameter("accountStatus", AccountStatus.ENABLED)
                .getResultList().stream()
                .filter(account -> AccountLevels.forIdentity(account.role(), account.teacherQualificationStatus())
                        .grants(AccessLevel.STUDENT))
                .map(CapabilityRow::id).collect(Collectors.toUnmodifiableSet());
    }

    public record CapabilityRow(UUID id, Role role, TeacherQualificationStatus teacherQualificationStatus) { }
}
