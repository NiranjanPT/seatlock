package com.seatlock.auth.service;

import com.seatlock.auth.config.JwtProperties;
import com.seatlock.auth.config.RefreshTokenProperties;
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
 *   <li><b>Reuse grace</b> (P16 F-J1, the "reuse interval" of Auth0/Okta): a token rotated less than
 *       {@code reuse-grace} (10 s) ago is accepted <em>once</em> more. Why: the SPA refreshes on every page load, so a
 *       reload while a refresh is in flight sends the old cookie again before the new one is stored. Over ~300 ms
 *       India→Sydney that happened in practice, and strict detection logged the user out. A second presentation, or
 *       any after the window, is still reuse and revokes the family.</li>
 * </ul>
 *
 * <p>Only SHA-256 hashes are stored, so the grace cannot hand back "the" successor issued a moment ago (its raw value
 * is gone by design). It issues a <em>fresh</em> successor in the same family instead. The earlier successor stays
 * valid too (the client may hold either one, whichever response reached the cookie jar last); both die together on
 * logout, on reuse detection and at their expiry.
 */
@Service
public class TokenService {

    private static final Logger log = LoggerFactory.getLogger(TokenService.class);

    private final RefreshTokenRepository refreshTokens;
    private final JwtService jwtService;
    private final Duration refreshTokenTtl;
    private final Duration reuseGrace;
    private final Clock clock;
    private final AuthMetrics metrics;

    public TokenService(RefreshTokenRepository refreshTokens, JwtService jwtService, JwtProperties jwtProperties,
            RefreshTokenProperties refreshTokenProperties, Clock clock, AuthMetrics metrics) {
        this.refreshTokens = refreshTokens;
        this.jwtService = jwtService;
        this.refreshTokenTtl = jwtProperties.refreshTokenTtl();
        this.reuseGrace = refreshTokenProperties.reuseGrace();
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
     * @throws InvalidRefreshTokenException if the token is unknown, expired, revoked, or reused outside the grace
     */
    @Transactional(noRollbackFor = InvalidRefreshTokenException.class)
    public TokenPair rotate(String rawRefreshToken) {
        Instant now = clock.instant();
        RefreshToken current = refreshTokens.findByTokenHash(OpaqueTokens.sha256Hex(rawRefreshToken))
                .orElseThrow(() -> new InvalidRefreshTokenException("unknown refresh token"));

        if (current.isRevoked()) {
            boolean insideWindow = current.getRevokedAt().isAfter(now.minus(reuseGrace));
            return revokedTokenPresented(current, current.getRevokedReason(), insideWindow, now);
        }
        if (current.isExpiredAt(now)) {
            throw new InvalidRefreshTokenException("refresh token expired");
        }
        // Atomic compare-and-set: if a concurrent request rotated this token a moment ago, we get 0 and lose.
        if (refreshTokens.revokeIfActive(current.getId(), now) == 1) {
            return issue(current.getUser(), current.getFamilyId(), now);
        }
        // Lost the race: the winner revoked it just now. Our entity is stale, so read the reason from the database
        // (ROTATED = two refreshes at once, e.g. a reload; LOGOUT = logged out meanwhile). The window check is left
        // to the SQL of useReuseGrace, which sees the winner's real revokedAt.
        RevocationReason reason = refreshTokens.findRevokedReasonById(current.getId())
                .orElseThrow(() -> new InvalidRefreshTokenException("refresh token already used"));
        return revokedTokenPresented(current, reason, !reuseGrace.isZero(), now);
    }

    /**
     * A revoked token was presented. Logged out or already caught as reuse: a stale client, rejected without alarm.
     * Rotated: accepted once inside the grace window, otherwise reuse (someone holds a copy) and the family is revoked.
     */
    private TokenPair revokedTokenPresented(RefreshToken token, RevocationReason reason, boolean insideWindow,
            Instant now) {
        if (reason != RevocationReason.ROTATED) {
            throw new InvalidRefreshTokenException("refresh token revoked (" + reason + ")");
        }
        // The window is re-checked atomically in SQL together with "grace not used yet" and "family still active"
        if (insideWindow && refreshTokens.useReuseGrace(token.getId(), now, now.minus(reuseGrace)) == 1) {
            log.info("Refresh token of family {} (user {}) presented again within the {} ms reuse grace: accepted once",
                    token.getFamilyId(), token.getUser().getId(), reuseGrace.toMillis());
            metrics.refreshTokenGraceUsed();
            return issue(token.getUser(), token.getFamilyId(), now);
        }
        // A token that was already exchanged comes back (again, or too late): someone holds a copy
        int revoked = refreshTokens.revokeFamily(token.getFamilyId(), now, RevocationReason.REUSE);
        log.warn("Refresh token reuse detected for user {}: revoked {} token(s) of family {}",
                token.getUser().getId(), revoked, token.getFamilyId());
        metrics.refreshTokenReused();
        throw new InvalidRefreshTokenException("refresh token reused");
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
