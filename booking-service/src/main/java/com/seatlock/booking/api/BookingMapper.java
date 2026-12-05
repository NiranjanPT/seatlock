package com.seatlock.booking.api;

import com.seatlock.booking.api.dto.BookingResponse;
import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.api.dto.SeatResponse;
import com.seatlock.booking.domain.Booking;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.domain.ShowSeat;
import com.seatlock.common.events.BookingEvent;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

/** Entity → response DTO mapping (MapStruct generates the implementation at compile time). */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, injectionStrategy = InjectionStrategy.CONSTRUCTOR,
        unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface BookingMapper {

    @Mapping(target = "holdId", source = "id")
    HoldResponse toResponse(SeatHold hold);

    @Mapping(target = "heldUntil", source = "holdExpiresAt")
    SeatResponse toResponse(ShowSeat seat);

    @Mapping(target = "bookingId", source = "id")
    @Mapping(target = "currency", constant = BookingEvent.CURRENCY_INR)
    BookingResponse toResponse(Booking booking);
}
