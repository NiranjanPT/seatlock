package com.seatlock.auth.api;

import com.seatlock.auth.config.JwtProperties;
import com.seatlock.auth.config.RefreshCookieProperties;
import java.time.Duration;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/**
 * The refresh-token cookie for browser clients ("web mode", selected by {@code X-Auth-Client: web}).
 *
 * <p>Why a cookie: in a browser, anything JavaScript can read (a JSON body kept in localStorage or memory) can be
 * stolen by one XSS bug. An {@code HttpOnly} cookie cannot be read by scripts at all; the browser only attaches it to
 * requests. The attributes narrow it down further:
 * <ul>
 *   <li>{@code HttpOnly}: invisible to {@code document.cookie}.</li>
 *   <li>{@code SameSite=Strict}: never sent on a request started by another site, the main CSRF defence.</li>
 *   <li>{@code Path=/api/v1/auth}: only sent to login/refresh/logout, never to the rest of the API.</li>
 *   <li>{@code Max-Age}: the refresh token's own lifetime (7 days).</li>
 *   <li>{@code Secure}: configurable, because local development runs on plain http://localhost.</li>
 * </ul>
 * No {@code __Host-} / {@code __Secure-} name prefix: both require {@code Secure}, and {@code __Host-} also requires
 * {@code Path=/}.
 */
@Component
public class RefreshCookies {

    /** Request header that selects web mode, and its only accepted value. */
    public static final String CLIENT_HEADER = "X-Auth-Client";
    public static final String WEB_CLIENT = "web";
    /** Mapping condition for the web-mode handler methods (a compile-time constant, usable in annotations). */
    static final String WEB_MODE = CLIENT_HEADER + "=" + WEB_CLIENT;

    public static final String NAME = "seatlock_refresh";
    public static final String PATH = "/api/v1/auth";

    private final Duration maxAge;
    private final boolean secure;

    public RefreshCookies(JwtProperties jwtProperties, RefreshCookieProperties cookieProperties) {
        this.maxAge = jwtProperties.refreshTokenTtl();
        this.secure = cookieProperties.secure();
    }

    /** A {@code Set-Cookie} value that stores {@code refreshToken} in the browser. */
    public String issue(String refreshToken) {
        return build(refreshToken, maxAge);
    }

    /** A {@code Set-Cookie} value that deletes the cookie: same name, path and attributes, {@code Max-Age=0}. */
    public String clear() {
        return build("", Duration.ZERO);
    }

    private String build(String value, Duration age) {
        return ResponseCookie.from(NAME, value)
                .httpOnly(true)
                .secure(secure)
                .sameSite("Strict")
                .path(PATH)
                .maxAge(age)
                .build()
                .toString();
    }
}
