package com.seatlock.auth.service;

import com.seatlock.auth.config.JwtProperties;
import com.seatlock.auth.domain.RefreshToken;
import com.seatlock.auth.domain.RevocationReason;
import com.seatlock.auth.domain.User;
import com.seatlock.auth.repository.RefreshTokenRepository;
import com.seatlock.common.security.jwt.JwtService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Issues access/refresh token pairs and implements refresh-token rotation with reuse detection.
 *
 * <ul>
 *   <li><b>Rotation:</b> every refresh revokes the presented token and issues a new one, so a stolen refresh token
 *       is only useful until the real client refreshes next.</li>
 *   <li><b>Families:</b> all tokens descending from one login share a {@code familyId}.</li>
 *   <li><b>Reuse detection</b> (OAuth 2.0 Security Best Current Practice): a <em>rotated</em> token that comes back
 *       means either the client or an attacker holds a copy. We cannot tell which, so the whole family is revoked and
 *       the user has to log in again. A token revoked by logout that comes back is only a stale client: rejected,
 *       but no alarm ({@link RevocationReason}).</li>
 * </ul>
 */
@Service
public class TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenService.class);

    private final RefreshTokenRepository refreshTokens;
    private final JwtService jwtService;
    private final Duration refreshTokenTtl;
    private final Clock clock;
    private final AuthMetrics metrics;

    public TokenService(RefreshTokenRepository refreshTokens, JwtService jwtService, JwtProperties jwtProperties,
            Clock clock, AuthMetrics metrics) {
        this.refreshTokens = refreshTokens;
        this.jwtService = jwtService;
        this.refreshTokenTtl = jwtProperties.refreshTokenTtl();
        this.clock = clock;
        this.metrics = metrics;
    }

    /** Issues the first token pair of a new login, starting a new token family. */
    @Transactional
    public TokenPair issueFor(User user) {
        return issue(user, UUID.randomUUID(), clock.instant());
    }

    /**
     * Exchanges a refresh token for a new pair and revokes the old token.
     *
     * <p>{@code noRollbackFor}: when reuse is detected we revoke the family <em>and then</em> throw. By default a
     * RuntimeException rolls the transaction back, which would silently undo that revocation.
     *
     * @throws InvalidRefreshTokenException if the token is unknown, expired, already revoked or lost a race
     */
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public TokenPair rotate(String rawRefreshToken) {
        Instant now = clock.instant();
        RefreshToken current = refreshTokens.findByTokenHash(OpaqueTokens.sha256Hex(rawRefreshToken))
                .orElseThrow(() -> new InvalidRefreshTokenException("unknown refresh token"));

        if (current.isRevoked()) {
            if (current.getRevokedReason() != RevocationReason.ROTATED) {
                // Logged out (or already caught as reuse): a stale client, nothing new to react to
                throw new InvalidRefreshTokenException("refresh token revoked (" + current.getRevokedReason() + ")");
            }
            // A token that was already exchanged comes back: someone holds a copy
            int revoked = refreshTokens.revokeFamily(current.getFamilyId(), now, RevocationReason.REUSE);
            log.warn("Refresh token reuse detected for user {}: revoked {} token(s) of family {}",
                    current.getUser().getId(), revoked, current.getFamilyId());
            metrics.refreshTokenReused();
            throw new InvalidRefreshTokenException("refresh token reused");
        }
        if (current.isExpiredAt(now)) {
            throw new InvalidRefreshTokenException("refresh token expired");
        }
        // Atomic compare-and-set: if a concurrent request rotated this token a moment ago, we get 0 and lose.
        if (refreshTokens.revokeIfActive(current.getId(), now) == 0) {
            throw new InvalidRefreshTokenException("refresh token already used");
        }
        return issue(current.getUser(), current.getFamilyId(), now);
    }

    /**
     * Logout: revokes the token's whole family (this session on this device). Unknown tokens are ignored, so
     * logout is idempotent and reveals nothing about the token.
     */
    @Transactional
    public void revoke(String rawRefreshToken) {
        refreshTokens.findByTokenHash(OpaqueTokens.sha256Hex(rawRefreshToken))
                .ifPresent(token -> refreshTokens.revokeFamily(token.getFamilyId(), clock.instant(),
                        RevocationReason.LOGOUT));
    }

    private TokenPair issue(User user, UUID familyId, Instant now) {
        String rawRefreshToken = OpaqueTokens.generate();
        refreshTokens.save(new RefreshToken(
                user, OpaqueTokens.sha256Hex(rawRefreshToken), familyId, now, now.plus(refreshTokenTtl)));

        String accessToken = jwtService.createAccessToken(user.getId(), user.getEmail(), user.getName(), user.getRole());
        return new TokenPair(accessToken, rawRefreshToken, jwtService.accessTokenTtl(), refreshTokenTtl);
    }
}
