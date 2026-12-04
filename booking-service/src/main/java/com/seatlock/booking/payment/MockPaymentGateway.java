package com.seatlock.booking.payment;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * A stand-in payment provider that behaves like a real one where it matters for the saga:
 * <ul>
 *   <li><b>Idempotent by booking id:</b> the first charge for a booking decides the outcome; repeating it returns the
 *       same result and reference (a real provider keeps this in its idempotency-key store).</li>
 *   <li><b>Takes time</b> ({@code mock-latency}), so the saga's "no DB transaction around payment" matters.</li>
 *   <li>Refunds are idempotent too, and a no-op for a booking that was never charged.</li>
 * </ul>
 * State lives in memory, as a provider's would live on its side. After a restart the mock has "forgotten" charges;
 * that only means a later refund is a no-op, which is harmless.
 */
@Component
public class MockPaymentGateway implements PaymentGateway {

    private static final Logger log = LoggerFactory.getLogger(MockPaymentGateway.class);

    private final PaymentProperties properties;
    private final Map<UUID, PaymentResult> charges = new ConcurrentHashMap<>();
    private final Set<UUID> refunds = ConcurrentHashMap.newKeySet();

    public MockPaymentGateway(PaymentProperties properties) {
        this.properties = properties;
    }

    @Override
    public PaymentResult charge(PaymentRequest request) {
        pause();
        return charges.computeIfAbsent(request.bookingId(), id -> {
            boolean decline = properties.simulationEnabled() && request.simulate() == PaymentSimulation.FAILURE;
            PaymentResult result = decline ? PaymentResult.declined()
                    : PaymentResult.approved("mock_pay_" + UUID.randomUUID().toString().replace("-", ""));
            log.info("Mock payment for booking {}: {}", id, result.approved() ? "approved" : "declined");
            return result;
        });
    }

    @Override
    public void refund(UUID bookingId) {
        PaymentResult charge = charges.get(bookingId);
        if (charge == null || !charge.approved()) {
            log.info("Mock refund for booking {}: nothing was charged", bookingId);
            return;
        }
        if (refunds.add(bookingId)) {
            log.info("Mock refund for booking {}: refunded {}", bookingId, charge.reference());
        }
    }

    /** True if an approved charge for the booking has been refunded (tests and diagnostics). */
    public boolean isRefunded(UUID bookingId) {
        return refunds.contains(bookingId);
    }

    private void pause() {
        if (properties.mockLatency().isZero()) {
            return;
        }
        try {
            Thread.sleep(properties.mockLatency());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new PaymentException("Interrupted while waiting for the payment provider", e);
        }
    }
}
