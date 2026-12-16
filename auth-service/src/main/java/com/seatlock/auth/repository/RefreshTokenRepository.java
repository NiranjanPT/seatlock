package com.seatlock.auth.repository;

import com.seatlock.auth.domain.RefreshToken;
import com.seatlock.auth.domain.RevocationReason;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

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
    @Query("""
            update RefreshToken t set t.revokedAt = :now, t.revokedReason = com.seatlock.auth.domain.RevocationReason.ROTATED
            where t.id = :id and t.revokedAt is null""")
    int revokeIfActive(@Param("id") UUID id, @Param("now") Instant now);

    /**
     * The reuse grace (P16 F-J1) as one atomic compare-and-set: marks a <em>rotated</em> token's single grace use as
     * spent, but only if
     * <ul>
     *   <li>it was rotated after {@code rotatedAfter} (inside the window),</li>
     *   <li>its grace is still unused (at most once; a concurrent second request waits for this row lock and then
     *       sees the grace taken),</li>
     *   <li>its family still has an active token (a logged-out or reuse-revoked session is never revived).</li>
     * </ul>
     *
     * @return 1 if this call took the grace, 0 otherwise
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update RefreshToken t set t.reuseGraceUsedAt = :now
            where t.id = :id
              and t.revokedReason = com.seatlock.auth.domain.RevocationReason.ROTATED
              and t.reuseGraceUsedAt is null
              and t.revokedAt > :rotatedAfter
              and exists (select s.id from RefreshToken s where s.familyId = t.familyId and s.revokedAt is null)""")
    int useReuseGrace(@Param("id") UUID id, @Param("now") Instant now, @Param("rotatedAfter") Instant rotatedAfter);

    /**
     * Why a token is revoked, read straight from the database (not from the persistence context, which a bulk UPDATE
     * by a concurrent request does not refresh). Empty while the token is active.
     */
    @Query("select t.revokedReason from RefreshToken t where t.id = :id")
    Optional<RevocationReason> findRevokedReasonById(@Param("id") UUID id);

    /**
     * Revokes every still-active token of a family: used on logout ({@code LOGOUT}) and when token reuse (theft) is
     * detected ({@code REUSE}). Tokens revoked earlier keep their original reason.
     *
     * @return number of tokens revoked
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update RefreshToken t set t.revokedAt = :now, t.revokedReason = :reason
            where t.familyId = :familyId and t.revokedAt is null""")
    int revokeFamily(@Param("familyId") UUID familyId, @Param("now") Instant now,
            @Param("reason") RevocationReason reason);

    /**
     * Ends every session of one user, on all devices: used when the bootstrap admin's password is rotated. Tokens
     * revoked earlier keep their original reason.
     *
     * @return number of tokens revoked
     */
    @Modifying(flushAutomatically = true)
    @Query("""
            update RefreshToken t set t.revokedAt = :now, t.revokedReason = :reason
            where t.user.id = :userId and t.revokedAt is null""")
    int revokeAllOfUser(@Param("userId") UUID userId, @Param("now") Instant now,
            @Param("reason") RevocationReason reason);

    /**
     * Housekeeping: deletes every token that has expired, revoked or not. An expired token can never be used again,
     * so its row only takes space. (Trade-off: replaying a deleted token is answered as "unknown" instead of
     * triggering reuse detection; it was useless to an attacker anyway, because it had expired.)
     *
     * @return number of rows deleted
     */
    @Transactional
    @Modifying
    @Query("delete from RefreshToken t where t.expiresAt < :before")
    int deleteExpiredBefore(@Param("before") Instant before);
}
