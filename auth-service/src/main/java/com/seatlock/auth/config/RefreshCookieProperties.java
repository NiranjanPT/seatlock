package com.seatlock.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code seatlock.auth.refresh-cookie.*}: the refresh-token cookie sent to browser clients (see
 * {@link com.seatlock.auth.api.RefreshCookies}).
 *
 * @param secure add the {@code Secure} attribute, so the browser only sends the cookie over HTTPS. From
 *               {@code REFRESH_COOKIE_SECURE}: {@code false} locally (plain http://localhost), {@code true} wherever the
 *               site is served over TLS.
 */
@ConfigurationProperties("seatlock.auth.refresh-cookie")
public record RefreshCookieProperties(boolean secure) {
}
