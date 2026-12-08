package io.github.iy88.project2.account.session;

import io.github.iy88.project2.account.kernel.AccountEntity;
import io.github.iy88.project2.account.kernel.AccountRecord;

import java.util.Optional;
import java.util.UUID;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

interface JpaAccountQueries extends Repository<AccountEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Transactional(propagation = Propagation.MANDATORY)
    @Query("select account from AccountEntity account where account.email = :email")
    Optional<AccountEntity> lockByEmail(@Param("email") String normalizedEmail);

    @Query("""
            select new io.github.iy88.project2.account.kernel.AccountRecord(
                account.id, account.email, account.displayName, account.role,
                account.teacherQualificationStatus, account.accountStatus, account.revision, account.credentialVersion)
            from AccountEntity account where account.id = :id
            """)
    Optional<AccountRecord> findIdentityById(@Param("id") UUID accountId);
}
