package com.seatlock.booking.service;

import com.seatlock.booking.client.CatalogClient;
import com.seatlock.booking.config.AuthenticatedUser;
import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.FailureReason;
import com.seatlock.booking.domain.IdempotencyRecord;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.domain.ShowSnapshot;
import com.seatlock.booking.payment.PaymentGateway;
import com.seatlock.booking.payment.PaymentRequest;
import com.seatlock.booking.payment.PaymentResult;
import com.seatlock.booking.payment.PaymentSimulation;
import com.seatlock.booking.repository.IdempotencyKeyRepository;
import com.seatlock.booking.repository.SeatHoldRepository;
import com.seatlock.common.catalog.ShowSeatingInfo;
import io.micrometer.core.instrument.Timer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Service;

/**
 * Checkout, as an <b>orchestrated saga</b>: this class decides the order of the steps and what to do when one fails;
 * each step is a local transaction in {@link CheckoutSteps}.
 *
 * <pre>
 *  1. replay?      the Idempotency-Key was seen before → return the stored response, do nothing else
 *  2. begin        hold checked, booking PENDING_PAYMENT, key IN_PROGRESS                  (DB transaction)
 *  3. charge       PaymentGateway, idempotent per booking id                               (NO transaction)
 *  4a. confirm     approved → seats BOOKED, booking CONFIRMED, booking.confirmed event      (DB transaction)
 *  4b. compensate  declined / error / hold lost → booking FAILED, seats released,
 *                  booking.failed event, refund if money may have been taken                (DB transaction)
 * </pre>
 *
 * Why not one big transaction (or 2PC) around everything: the payment provider is a remote system that cannot take
 * part in our database transaction, and holding row locks and a connection while waiting for it would throttle the
 * whole service. Instead every step commits on its own and failure is handled by explicit compensation.
 *
 * <p>If this instance dies mid-saga, the booking stays PENDING_PAYMENT; {@link CheckoutRecovery} fails it (with a
 * refund) after {@code seatlock.checkout.stale-after}.
 */
@Service
public class CheckoutService {

    private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);

    private final CheckoutSteps steps;
    private final PaymentGateway payment;
    private final RefundService refunds;
    private final SeatHoldRepository holds;
    private final IdempotencyKeyRepository idempotencyKeys;
    private final CatalogClient catalog;
    private final ShowSnapshotRecorder snapshots;
    private final BookingMetrics metrics;

    public CheckoutService(CheckoutSteps steps, PaymentGateway payment, RefundService refunds,
            SeatHoldRepository holds, IdempotencyKeyRepository idempotencyKeys, CatalogClient catalog,
            ShowSnapshotRecorder snapshots, BookingMetrics metrics) {
        this.steps = steps;
        this.payment = payment;
        this.refunds = refunds;
        this.holds = holds;
        this.idempotencyKeys = idempotencyKeys;
        this.catalog = catalog;
        this.snapshots = snapshots;
        this.metrics = metrics;
    }

    /**
     * Runs checkout for the user's hold, or returns the stored outcome of an earlier request with the same key.
     *
     * @return the HTTP status and body to answer with (identical for the first request and every replay)
     */
    public CheckoutResult checkout(AuthenticatedUser user, String idempotencyKey, UUID holdId,
            PaymentSimulation simulate) {
        Timer.Sample sample = Timer.start();
        BookingMetrics.CheckoutOutcome outcome = BookingMetrics.CheckoutOutcome.REJECTED;
        try {
            CheckoutResult result = run(user, idempotencyKey, holdId, simulate);
            outcome = result.replayed() ? BookingMetrics.CheckoutOutcome.REPLAYED
                    : result.isProblem() ? BookingMetrics.CheckoutOutcome.FAILED
                    : BookingMetrics.CheckoutOutcome.CONFIRMED;
            return result;
        } finally {
            sample.stop(metrics.checkoutTimer(outcome));
        }
    }

    private CheckoutResult run(AuthenticatedUser user, String idempotencyKey, UUID holdId,
            PaymentSimulation simulate) {
        String requestHash = requestHash(holdId, simulate);

        // 1. A key seen before: never run checkout (or payment) twice
        Optional<IdempotencyRecord> seen = idempotencyKeys.find(user.id(), idempotencyKey);
        if (seen.isPresent()) {
            return replay(seen.get(), requestHash);
        }

        // 2. begin: show details from catalog first (a remote call, so outside the transaction)
        SeatHold hold = holds.findById(holdId)
                .orElseThrow(() -> new ResourceNotFoundException("Hold " + holdId + " does not exist"));
        if (!hold.getUserId().equals(user.id())) {
            throw new NotHoldOwnerException(holdId);
        }
        ShowSeatingInfo seating = catalog.getSeating(hold.getShowId());
        snapshots.record(seating);
        ShowSnapshot show = ShowSnapshot.of(seating);
        Booking booking;
        try {
            booking = steps.begin(new CheckoutSteps.BeginCommand(user.id(), user.email(), user.name(),
                    idempotencyKey, requestHash, holdId, show));
        } catch (DataIntegrityViolationException e) {
            // A concurrent request won: the same key (primary key) or another checkout of this hold (unique index)
            Optional<IdempotencyRecord> winner = idempotencyKeys.find(user.id(), idempotencyKey);
            if (winner.isPresent()) {
                return replay(winner.get(), requestHash);
            }
            if (Constraints.violated(e, CheckoutSteps.ONE_BOOKING_PER_HOLD)) {
                throw new CheckoutInProgressException();
            }
            throw e;
        }
        UUID bookingId = booking.getId();

        // 3. charge, with no transaction open
        PaymentResult result;
        try {
            result = payment.charge(new PaymentRequest(bookingId, user.id(), booking.getAmount(), simulate));
        } catch (RuntimeException e) {
            // Unknown outcome (timeout, provider down): assume money may have been taken and refund it
            log.warn("Payment for booking {} failed: {}", bookingId, e.toString());
            return compensate(bookingId, FailureReason.PAYMENT_ERROR, true);
        }
        if (!result.approved()) {
            return compensate(bookingId, FailureReason.PAYMENT_DECLINED, false);
        }

        // 4a. confirm; if the hold was lost meanwhile, 4b with a refund
        try {
            steps.confirm(bookingId, result.reference());
        } catch (HoldLostException | BookingNotPendingException | OptimisticLockingFailureException e) {
            log.info("Booking {} could not be confirmed after payment: {}", bookingId, e.getMessage());
            // No-op if recovery already failed the booking; either way this approved charge is refunded
            steps.compensate(bookingId, FailureReason.HOLD_LOST, true);
            refunds.refundApprovedCharge(bookingId);
            return finished(bookingId);
        }
        return finished(bookingId);
    }

    /**
     * 4b. Compensation is a no-op if someone else (the recovery job) already finished the booking; their outcome and
     * their stored response then stand.
     */
    private CheckoutResult compensate(UUID bookingId, FailureReason reason, boolean refundOwed) {
        steps.compensate(bookingId, reason, refundOwed);
        refunds.refundIfOwed(bookingId);
        return finished(bookingId);
    }

    /** The response stored by whichever step finished the booking. */
    private CheckoutResult finished(UUID bookingId) {
        IdempotencyRecord record = idempotencyKeys.findByBookingId(bookingId).orElseThrow();
        return new CheckoutResult(record.responseStatus(), record.responseBody(), bookingId, false);
    }

    private static CheckoutResult replay(IdempotencyRecord record, String requestHash) {
        if (!record.requestHash().equals(requestHash)) {
            throw new IdempotencyKeyReusedException();
        }
        if (!record.isCompleted()) {
            throw new CheckoutInProgressException();
        }
        return new CheckoutResult(record.responseStatus(), record.responseBody(), record.bookingId(), true);
    }

    /** What makes two checkout requests "the same request". */
    static String requestHash(UUID holdId, PaymentSimulation simulate) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((holdId + "|" + simulate).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always available", e);
        }
    }
}
