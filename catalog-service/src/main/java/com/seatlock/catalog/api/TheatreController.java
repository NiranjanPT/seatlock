package com.seatlock.catalog.api;

import com.seatlock.catalog.api.dto.SeatLayoutResponse;
import com.seatlock.catalog.api.dto.TheatreDetailsResponse;
import com.seatlock.catalog.api.dto.TheatreResponse;
import com.seatlock.catalog.service.TheatreService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Public theatre browsing: no token needed. */
@RestController
@RequestMapping("/api/v1/theatres")
@Tag(name = "Theatres")
public class TheatreController {

    private final TheatreService theatres;

    public TheatreController(TheatreService theatres) {
        this.theatres = theatres;
    }

    @GetMapping
    public List<TheatreResponse> list(@RequestParam(required = false) @Size(max = 100) String city) {
        return theatres.list(city == null || city.isBlank() ? null : city.trim());
    }

    @GetMapping("/{id}")
    public TheatreDetailsResponse get(@PathVariable UUID id) {
        return theatres.get(id);
    }

    @GetMapping("/{theatreId}/screens/{screenId}/layout")
    public SeatLayoutResponse layout(@PathVariable UUID theatreId, @PathVariable UUID screenId) {
        return theatres.getLayout(theatreId, screenId);
    }
}
