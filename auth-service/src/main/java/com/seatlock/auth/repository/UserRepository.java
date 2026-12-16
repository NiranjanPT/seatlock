package com.seatlock.auth.repository;

import com.seatlock.auth.domain.User;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserRepository extends JpaRepository<User, UUID> {

    /** @param email a normalised (trimmed, lower-cased) email */
    Optional<User> findByEmail(String email);

    /** @param email a normalised (trimmed, lower-cased) email */
    boolean existsByEmail(String email);

    /**
     * Replaces a password hash only if it is still the one the caller compared against: an atomic compare-and-set in
     * SQL. If two replicas start at once with the same new password, exactly one gets 1 and the other gets 0.
     * A bulk update bypasses {@code @Version} and {@code @UpdateTimestamp}, so both columns are set here.
     *
     * @return 1 if this call replaced the hash, 0 if somebody else changed it first
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
            update User u set u.passwordHash = :newHash, u.updatedAt = :now, u.version = u.version + 1
            where u.id = :id and u.passwordHash = :oldHash""")
    int replacePasswordHash(@Param("id") UUID id, @Param("oldHash") String oldHash,
            @Param("newHash") String newHash, @Param("now") Instant now);
}
