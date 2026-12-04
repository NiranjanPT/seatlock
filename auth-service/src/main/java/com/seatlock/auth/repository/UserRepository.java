package com.seatlock.auth.repository;

import com.seatlock.auth.domain.User;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserRepository extends JpaRepository<User, UUID> {

    /** @param email a normalised (trimmed, lower-cased) email */
    Optional<User> findByEmail(String email);

    /** @param email a normalised (trimmed, lower-cased) email */
    boolean existsByEmail(String email);
}
