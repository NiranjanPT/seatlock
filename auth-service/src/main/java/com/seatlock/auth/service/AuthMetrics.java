package com.seatlock.auth.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

/**
 * Security signals of auth-service, for dashboards and alerts (P15):
 * <ul>
 *   <li>{@code seatlock_auth_logins_total{outcome="success"|"failure"}}: a burst of failures is credential stuffing
 *       or a broken client. No email in any tag: tags are low-cardinality labels, and personal data stays out of
 *       metrics just as it stays out of logs.</li>
 *   <li>{@code seatlock_auth_refresh_reuse_total}: rotated refresh tokens presented again, each one revoking a whole
 *       session. Should stay at 0; any increase means a stolen token or a client that refreshes twice at once.</li>
 *   <li>{@code seatlock_auth_refresh_grace_total}: rotated refresh tokens accepted once more inside the reuse grace
 *       window (a reload racing its own refresh, P16 F-J1). Normal at a low rate; a jump means clients race their
 *       refreshes.</li>
 *   <li>{@code seatlock_auth_admin_password_synced_total}: the bootstrap admin's password was changed to the configured
 *       one at startup (a rotation, P17). At most 1 per pod start; an increase nobody planned needs a look.</li>
 * </ul>
 */
@Component
public class AuthMetrics {

    private final Counter loginSuccess;
    private final Counter loginFailure;
    private final Counter refreshReuse;
    private final Counter refreshGrace;
    private final Counter adminPasswordSynced;

    public AuthMetrics(MeterRegistry registry) {
        // Registered up front (at 0), so dashboards show 0 instead of "no data"
        this.loginSuccess = logins(registry, "success");
        this.loginFailure = logins(registry, "failure");
        this.refreshReuse = Counter.builder("seatlock.auth.refresh.reuse")
                .description("Rotated refresh tokens presented again (session revoked as possibly stolen)")
                .register(registry);
        this.refreshGrace = Counter.builder("seatlock.auth.refresh.grace")
                .description("Rotated refresh tokens accepted once more inside the reuse grace window")
                .register(registry);
        this.adminPasswordSynced = Counter.builder("seatlock.auth.admin.password.synced")
                .description("Bootstrap admin password changed to the configured one at startup")
                .register(registry);
    }

    public void loginSucceeded() {
        loginSuccess.increment();
    }

    public void loginFailed() {
        loginFailure.increment();
    }

    public void refreshTokenReused() {
        refreshReuse.increment();
    }

    public void refreshTokenGraceUsed() {
        refreshGrace.increment();
    }

    public void adminPasswordSynced() {
        adminPasswordSynced.increment();
    }

    private static Counter logins(MeterRegistry registry, String outcome) {
        return Counter.builder("seatlock.auth.logins")
                .description("Login attempts by outcome")
                .tag("outcome", outcome)
                .register(registry);
    }
}
