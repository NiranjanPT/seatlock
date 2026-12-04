package com.seatlock.booking.api;

import com.seatlock.booking.api.dto.HoldResponse;
import com.seatlock.booking.api.dto.SeatResponse;
import com.seatlock.booking.domain.SeatHold;
import com.seatlock.booking.domain.ShowSeat;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

/** Entity → response DTO mapping (MapStruct generates the implementation at compile time). */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface BookingMapper {

    @Mapping(target = "holdId", source = "id")
    HoldResponse toResponse(SeatHold hold);

    @Mapping(target = "heldUntil", source = "holdExpiresAt")
    SeatResponse toResponse(ShowSeat seat);
}
