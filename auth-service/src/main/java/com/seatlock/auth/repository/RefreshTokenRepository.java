package com.seatlock.auth.repository;

import com.seatlock.auth.domain.RefreshToken;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, UUID> {

    /** Looks a token up by the SHA-256 hash of its raw value (the raw value is never stored). */
    Optional<RefreshToken> findByTokenHash(String tokenHash);

    /**
     * Revokes one token only if it is still active: an atomic compare-and-set in SQL. PostgreSQL row-locks the row
     * for the UPDATE, so if two requests race with the same token, exactly one gets 1 and the other gets 0.
     *
     * @return 1 if this call revoked the token, 0 if it was already revoked
     */
    @Modifying(flushAutomatically = true)
    @Query("update RefreshToken t set t.revokedAt = :now where t.id = :id and t.revokedAt is null")
    int revokeIfActive(@Param("id") UUID id, @Param("now") Instant now);

    /**
     * Revokes every still-active token of a family: used on logout and when token reuse (theft) is detected.
     *
     * @return number of tokens revoked
     */
    @Modifying(flushAutomatically = true)
    @Query("update RefreshToken t set t.revokedAt = :now where t.familyId = :familyId and t.revokedAt is null")
    int revokeFamily(@Param("familyId") UUID familyId, @Param("now") Instant now);
}
