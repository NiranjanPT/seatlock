package com.seatlock.booking.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.seatlock.booking.client.CatalogClient;
import com.seatlock.booking.config.AuthenticatedUser;
import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.FailureReason;
import com.seatlock.booking.domain.IdempotencyRecord;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.payment.PaymentException;
import com.seatlock.booking.payment.PaymentGateway;
import com.seatlock.booking.payment.PaymentResult;
import com.seatlock.booking.payment.PaymentSimulation;
import com.seatlock.booking.repository.BookingRepository;
import com.seatlock.booking.repository.IdempotencyKeyRepository;
import com.seatlock.booking.repository.SeatHoldRepository;
import com.seatlock.common.catalog.ShowSeatingInfo;
import com.seatlock.common.security.Role;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;

/** The orchestration rules of the saga: which step follows which outcome. The steps themselves are mocked. */
class CheckoutServiceTest {

    private final CheckoutSteps steps = mock(CheckoutSteps.class);
    private final PaymentGateway payment = mock(PaymentGateway.class);
    private final RefundService refunds = mock(RefundService.class);
    private final SeatHoldRepository holds = mock(SeatHoldRepository.class);
    private final IdempotencyKeyRepository keys = mock(IdempotencyKeyRepository.class);
    private final CatalogClient catalog = mock(CatalogClient.class);

    private final AuthenticatedUser user = new AuthenticatedUser(UUID.randomUUID(), "a@example.com", "A", Role.USER);
    private final String key = "key-1";
    private SeatHold hold;
    private Booking booking;
    private UUID bookingId;
    private CheckoutService service;

    @BeforeEach
    void setUp() {
        service = new CheckoutService(steps, payment, refunds, holds, keys, catalog, mock(ShowSnapshotRecorder.class),
                new BookingMetrics(new SimpleMeterRegistry(), mock(BookingRepository.class)));
        hold = new SeatHold(UUID.randomUUID(), user.id(), UUID.randomUUID(), List.of("A1"), new BigDecimal("150.00"),
                Instant.now().plusSeconds(300));
        booking = mock(Booking.class);
        bookingId = UUID.randomUUID();
        when(booking.getId()).thenReturn(bookingId);
        when(booking.getAmount()).thenReturn(new BigDecimal("150.00"));
        when(holds.findById(hold.getId())).thenReturn(Optional.of(hold));
        when(catalog.getSeating(hold.getShowId())).thenReturn(new ShowSeatingInfo(hold.getShowId(), UUID.randomUUID(),
                "Orbit", UUID.randomUUID(), "Garden City", "Bengaluru", UUID.randomUUID(), "Screen 1",
                Instant.now().plusSeconds(86_400), Instant.now().plusSeconds(93_600), List.of(), Map.of()));
        when(keys.find(user.id(), key)).thenReturn(Optional.empty());
        when(steps.begin(any())).thenReturn(booking);
        when(keys.findByBookingId(bookingId)).thenReturn(Optional.of(completed(201, "{\"ok\":true}")));
    }

    private IdempotencyRecord completed(int status, String body) {
        return new IdempotencyRecord(user.id(), key, CheckoutService.requestHash(hold.getId(),
                PaymentSimulation.SUCCESS), bookingId, IdempotencyRecord.Status.COMPLETED, status, body);
    }

    private CheckoutResult checkout() {
        return service.checkout(user, key, hold.getId(), PaymentSimulation.SUCCESS);
    }

    @Test
    void approvedPaymentIsConfirmedAndTheStoredResponseReturned() {
        when(payment.charge(any())).thenReturn(PaymentResult.approved("ref-1"));

        CheckoutResult result = checkout();

        InOrder order = inOrder(steps, payment);
        order.verify(steps).begin(any());
        order.verify(payment).charge(any());
        order.verify(steps).confirm(bookingId, "ref-1");
        verify(steps, never()).compensate(any(), any(), anyBoolean());
        assertThat(result).isEqualTo(new CheckoutResult(201, "{\"ok\":true}", bookingId, false));
    }

    @Test
    void aDeclinedPaymentIsCompensatedWithoutARefund() {
        when(payment.charge(any())).thenReturn(PaymentResult.declined());

        checkout();

        verify(steps).compensate(bookingId, FailureReason.PAYMENT_DECLINED, false);
        verify(steps, never()).confirm(any(), anyString());
    }

    @Test
    void aPaymentErrorIsCompensatedAndRefundedBecauseTheOutcomeIsUnknown() {
        when(payment.charge(any())).thenThrow(new PaymentException("timeout"));

        checkout();

        InOrder order = inOrder(steps, refunds);
        order.verify(steps).compensate(bookingId, FailureReason.PAYMENT_ERROR, true);
        order.verify(refunds).refundIfOwed(bookingId);
    }

    @Test
    void losingTheHoldAfterPaymentCompensatesAndRefundsTheApprovedCharge() {
        when(payment.charge(any())).thenReturn(PaymentResult.approved("ref-1"));
        when(steps.confirm(bookingId, "ref-1")).thenThrow(new HoldLostException(hold.getId(), "it is EXPIRED"));

        checkout();

        InOrder order = inOrder(steps, refunds);
        order.verify(steps).compensate(bookingId, FailureReason.HOLD_LOST, true);
        order.verify(refunds).refundApprovedCharge(bookingId);
    }

    @Test
    void anOptimisticLockConflictOnConfirmIsTreatedAsALostHold() {
        when(payment.charge(any())).thenReturn(PaymentResult.approved("ref-1"));
        when(steps.confirm(bookingId, "ref-1")).thenThrow(new ObjectOptimisticLockingFailureException(
                SeatHold.class, hold.getId()));

        checkout();

        verify(steps).compensate(bookingId, FailureReason.HOLD_LOST, true);
        verify(refunds).refundApprovedCharge(bookingId);
    }

    @Test
    void aCompletedKeyIsReplayedWithoutAnyWork() {
        when(keys.find(user.id(), key)).thenReturn(Optional.of(completed(402, "{\"declined\":true}")));

        CheckoutResult result = checkout();

        assertThat(result).isEqualTo(new CheckoutResult(402, "{\"declined\":true}", bookingId, true));
        verifyNoInteractions(steps, payment, catalog);
    }

    @Test
    void aKeyStillInProgressIsA409AndAKeyReusedForAnotherRequestA422() {
        IdempotencyRecord inProgress = new IdempotencyRecord(user.id(), key,
                CheckoutService.requestHash(hold.getId(), PaymentSimulation.SUCCESS), bookingId,
                IdempotencyRecord.Status.IN_PROGRESS, null, null);
        when(keys.find(user.id(), key)).thenReturn(Optional.of(inProgress));

        assertThatThrownBy(this::checkout).isInstanceOf(CheckoutInProgressException.class);
        assertThatThrownBy(() -> service.checkout(user, key, hold.getId(), PaymentSimulation.FAILURE))
                .isInstanceOf(IdempotencyKeyReusedException.class);
        verifyNoInteractions(payment);
    }

    @Test
    void losingTheBeginRaceToTheSameKeyReplaysTheWinner() {
        when(steps.begin(any())).thenThrow(new DuplicateKeyException("idempotency_keys_pkey"));
        when(keys.find(user.id(), key)).thenReturn(Optional.empty(), Optional.of(completed(201, "{\"won\":1}")));

        CheckoutResult result = checkout();

        assertThat(result.replayed()).isTrue();
        assertThat(result.body()).isEqualTo("{\"won\":1}");
        verifyNoInteractions(payment);
    }

    @Test
    void someoneElsesHoldIsRefusedBeforeAnything() {
        SeatHold others = new SeatHold(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), List.of("A1"),
                BigDecimal.TEN, Instant.now().plusSeconds(300));
        when(holds.findById(others.getId())).thenReturn(Optional.of(others));

        assertThatThrownBy(() -> service.checkout(user, key, others.getId(), PaymentSimulation.SUCCESS))
                .isInstanceOf(NotHoldOwnerException.class);
        verifyNoInteractions(steps, payment, catalog);
    }

    @Test
    void requestHashDependsOnHoldAndSimulation() {
        UUID holdId = UUID.randomUUID();
        assertThat(CheckoutService.requestHash(holdId, PaymentSimulation.SUCCESS))
                .hasSize(64)
                .isEqualTo(CheckoutService.requestHash(holdId, PaymentSimulation.SUCCESS))
                .isNotEqualTo(CheckoutService.requestHash(holdId, PaymentSimulation.FAILURE))
                .isNotEqualTo(CheckoutService.requestHash(UUID.randomUUID(), PaymentSimulation.SUCCESS));
    }
}
