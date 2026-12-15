package com.fluxisai.gmail;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

import jakarta.persistence.LockModeType;

public interface ConnectedAccountRepository extends JpaRepository<ConnectedAccount, UUID> {

    Optional<ConnectedAccount> findByUserIdAndProvider(UUID userId, ConnectedAccountProvider provider);

    /** {@code SELECT … FOR UPDATE}: two token refreshes cannot overwrite each other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select account from ConnectedAccount account where account.id = :id and account.userId = :userId")
    Optional<ConnectedAccount> findForUpdate(UUID id, UUID userId);
}
