package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.catalog.config.DemoDataSeeder;
import com.seatlock.catalog.domain.Show;
import com.seatlock.catalog.domain.Theatre;
import com.seatlock.catalog.repository.MovieRepository;
import com.seatlock.catalog.repository.ScreenRepository;
import com.seatlock.catalog.repository.SeatLayoutRepository;
import com.seatlock.catalog.repository.ShowRepository;
import com.seatlock.catalog.repository.TheatreRepository;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

/**
 * The {@code demo} profile seeds a realistic catalog on startup, exactly once. This class has its own profile set, so
 * Spring builds a separate context with its own, empty database for it: the counts below are exact.
 */
@SpringBootTest
@Import(TestcontainersConfiguration.class)
@ActiveProfiles({"test", "demo"})
class DemoDataSeederIT {

    private static final ZoneId CINEMA_ZONE = ZoneId.of("Asia/Kolkata");

    @Autowired
    private DemoDataSeeder seeder;
    @Autowired
    private MovieRepository movies;
    @Autowired
    private TheatreRepository theatres;
    @Autowired
    private ScreenRepository screens;
    @Autowired
    private SeatLayoutRepository layouts;
    @Autowired
    private ShowRepository shows;

    @Test
    void seedsTenMoviesFourTheatresInThreeCitiesAndAWeekOfShows() {
        assertThat(movies.count()).isEqualTo(10);
        assertThat(theatres.findAll()).hasSize(4)
                .extracting(Theatre::getCity).containsOnly("Mumbai", "Pune", "Bengaluru");
        assertThat(screens.count()).isEqualTo(8);
        assertThat(layouts.count()).isEqualTo(8);

        // 8 screens × 3 slots × 7 days, minus today's slots that had already passed when the test started
        assertThat(shows.count()).isBetween(8L * 3 * 6, 8L * 3 * 7);
        LocalDate today = LocalDate.now(CINEMA_ZONE);
        Set<LocalDate> days = shows.findAll().stream()
                .map(Show::getStartTime)
                .map(start -> start.atZone(CINEMA_ZONE).toLocalDate())
                .collect(Collectors.toSet());
        for (int day = 1; day < 7; day++) {
            assertThat(days).contains(today.plusDays(day));
        }
    }

    @Test
    void runningAgainAddsNothing() throws Exception {
        long showsBefore = shows.count();

        seeder.run(null);

        assertThat(movies.count()).isEqualTo(10);
        assertThat(shows.count()).isEqualTo(showsBefore);
    }
}
