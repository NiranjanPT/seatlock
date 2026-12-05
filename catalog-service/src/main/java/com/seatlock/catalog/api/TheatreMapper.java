package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.ScreenResponse;
import com.seatlock.catalog.api.dto.TheatreDetailsResponse;
import com.seatlock.catalog.api.dto.TheatreResponse;
import com.seatlock.catalog.domain.Screen;
import com.seatlock.catalog.domain.Theatre;
import java.util.List;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

/** Theatre and screen entities → DTOs. */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, injectionStrategy = InjectionStrategy.CONSTRUCTOR,
        unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface TheatreMapper {

    TheatreResponse toResponse(Theatre theatre);

    ScreenResponse toResponse(Screen screen);

    @Mapping(target = "id", source = "theatre.id")
    @Mapping(target = "name", source = "theatre.name")
    @Mapping(target = "city", source = "theatre.city")
    @Mapping(target = "address", source = "theatre.address")
    @Mapping(target = "screens", source = "screens")
    TheatreDetailsResponse toDetails(Theatre theatre, List<Screen> screens);
}
