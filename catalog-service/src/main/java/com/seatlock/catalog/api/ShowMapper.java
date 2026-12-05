package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.AdminShowResponse;
import com.seatlock.catalog.api.dto.SeatLayoutResponse;
import com.seatlock.catalog.api.dto.ShowDetailsResponse;
import com.seatlock.catalog.api.dto.ShowResponse;
import com.seatlock.catalog.api.dto.ShowtimeResponse;
import com.seatlock.catalog.domain.Seat;
import com.seatlock.catalog.domain.SeatLayout;
import com.seatlock.catalog.domain.Show;
import com.seatlock.common.catalog.SeatCategory;
import com.seatlock.common.catalog.SeatInfo;
import com.seatlock.common.catalog.ShowSeatingInfo;
import java.math.BigDecimal;
import java.util.EnumMap;
import java.util.Map;
import org.mapstruct.InjectionStrategy;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.MappingConstants;
import org.mapstruct.ReportingPolicy;

/**
 * Shows, seat layouts and seats → DTOs. Reuses {@link MovieMapper} and {@link TheatreMapper} for nested objects.
 *
 * <p>{@code injectionStrategy = CONSTRUCTOR} (on every mapper): the generated {@code ShowMapperImpl} receives those two
 * mappers through its constructor into final fields, like every other bean here, instead of {@code @Autowired} fields
 * (immutable, and constructible without Spring).
 */
@Mapper(componentModel = MappingConstants.ComponentModel.SPRING, injectionStrategy = InjectionStrategy.CONSTRUCTOR,
        unmappedTargetPolicy = ReportingPolicy.ERROR, uses = {MovieMapper.class, TheatreMapper.class})
public interface ShowMapper {

    /** {@code seatId} comes from {@link Seat#getSeatId()}, e.g. "A7". */
    SeatInfo toSeatInfo(Seat seat);

    @Mapping(target = "rows", source = "rowCount")
    @Mapping(target = "cols", source = "colCount")
    @Mapping(target = "seatCount", expression = "java(layout.getSeats().size())")
    SeatLayoutResponse toLayoutResponse(SeatLayout layout);

    @Mapping(target = "movieId", source = "movie.id")
    @Mapping(target = "screenId", source = "screen.id")
    ShowResponse toResponse(Show show);

    @Mapping(target = "screenId", source = "screen.id")
    @Mapping(target = "screenName", source = "screen.name")
    ShowtimeResponse toShowtime(Show show);

    @Mapping(target = "id", source = "show.id")
    @Mapping(target = "startTime", source = "show.startTime")
    @Mapping(target = "endTime", source = "show.endTime")
    @Mapping(target = "movie", source = "show.movie")
    @Mapping(target = "theatre", source = "show.screen.theatre")
    @Mapping(target = "screen", source = "show.screen")
    @Mapping(target = "layout", source = "layout")
    @Mapping(target = "prices", source = "show.prices")
    ShowDetailsResponse toDetails(Show show, SeatLayout layout);

    @Mapping(target = "showId", source = "show.id")
    @Mapping(target = "movieId", source = "show.movie.id")
    @Mapping(target = "movieTitle", source = "show.movie.title")
    @Mapping(target = "theatreId", source = "show.screen.theatre.id")
    @Mapping(target = "theatreName", source = "show.screen.theatre.name")
    @Mapping(target = "city", source = "show.screen.theatre.city")
    @Mapping(target = "screenId", source = "show.screen.id")
    @Mapping(target = "screenName", source = "show.screen.name")
    @Mapping(target = "startTime", source = "show.startTime")
    @Mapping(target = "endTime", source = "show.endTime")
    @Mapping(target = "seats", source = "layout.seats")
    @Mapping(target = "prices", source = "show.prices")
    ShowSeatingInfo toSeatingInfo(Show show, SeatLayout layout);

    @Mapping(target = "movieId", source = "movie.id")
    @Mapping(target = "movieTitle", source = "movie.title")
    @Mapping(target = "theatreId", source = "screen.theatre.id")
    @Mapping(target = "theatreName", source = "screen.theatre.name")
    @Mapping(target = "city", source = "screen.theatre.city")
    @Mapping(target = "screenId", source = "screen.id")
    @Mapping(target = "screenName", source = "screen.name")
    AdminShowResponse toAdminShow(Show show);

    /** Prices are always emitted in category order (SILVER, GOLD, RECLINER). */
    default Map<SeatCategory, BigDecimal> copyPrices(Map<SeatCategory, BigDecimal> prices) {
        Map<SeatCategory, BigDecimal> sorted = new EnumMap<>(SeatCategory.class);
        sorted.putAll(prices);
        return sorted;
    }
}
