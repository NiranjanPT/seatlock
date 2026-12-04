package com.seatlock.booking;

import com.seatlock.booking.payment.MockPaymentGateway;
import com.seatlock.booking.payment.PaymentException;
import com.seatlock.booking.payment.PaymentGateway;
import com.seatlock.booking.payment.PaymentRequest;
import com.seatlock.booking.payment.PaymentResult;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The application's {@link MockPaymentGateway}, wrapped so tests can look inside and steer it:
 * <ul>
 *   <li>count charges and refunds per booking, and record whether a database transaction was open during a charge;</li>
 *   <li>run code <em>while</em> a payment is in flight ({@link #beforeCharge}), e.g. let the sweeper or the recovery
 *       job act at exactly that moment;</li>
 *   <li>make the provider fail ({@link #failCharges}, {@link #failNextRefunds}).</li>
 * </ul>
 * Registered as the {@code @Primary} {@link PaymentGateway} by {@link PaymentTestConfiguration}; reset after each test.
 */
public class TestPaymentGateway implements PaymentGateway {

    private final MockPaymentGateway delegate;
    private final Map<UUID, AtomicInteger> charges = new ConcurrentHashMap<>();
    private final Map<UUID, AtomicInteger> refunds = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> transactionOpenDuringCharge = new ConcurrentHashMap<>();
    private final AtomicInteger refundFailuresLeft = new AtomicInteger();
    private volatile Consumer<PaymentRequest> beforeCharge = request -> { };
    private volatile boolean failCharges;

    public TestPaymentGateway(MockPaymentGateway delegate) {
        this.delegate = delegate;
    }

    @Override
    public PaymentResult charge(PaymentRequest request) {
        charges.computeIfAbsent(request.bookingId(), id -> new AtomicInteger()).incrementAndGet();
        transactionOpenDuringCharge.put(request.bookingId(),
                TransactionSynchronizationManager.isActualTransactionActive());
        beforeCharge.accept(request);
        if (failCharges) {
            throw new PaymentException("Simulated provider timeout");
        }
        return delegate.charge(request);
    }

    @Override
    public void refund(UUID bookingId) {
        refunds.computeIfAbsent(bookingId, id -> new AtomicInteger()).incrementAndGet();
        if (refundFailuresLeft.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new PaymentException("Simulated refund failure");
        }
        delegate.refund(bookingId);
    }

    /** Runs {@code action} inside every charge, before the provider answers (i.e. while the payment is in flight). */
    public void beforeCharge(Consumer<PaymentRequest> action) {
        this.beforeCharge = action;
    }

    public void failCharges() {
        this.failCharges = true;
    }

    public void failNextRefunds(int count) {
        refundFailuresLeft.set(count);
    }

    public int charges(UUID bookingId) {
        AtomicInteger count = charges.get(bookingId);
        return count == null ? 0 : count.get();
    }

    public int refundCalls(UUID bookingId) {
        AtomicInteger count = refunds.get(bookingId);
        return count == null ? 0 : count.get();
    }

    /** True if an approved charge of the booking was actually refunded by the provider. */
    public boolean refunded(UUID bookingId) {
        return delegate.isRefunded(bookingId);
    }

    public Boolean transactionOpenDuringCharge(UUID bookingId) {
        return transactionOpenDuringCharge.get(bookingId);
    }

    public void reset() {
        beforeCharge = request -> { };
        failCharges = false;
        refundFailuresLeft.set(0);
    }
}
