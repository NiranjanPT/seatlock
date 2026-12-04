package com.seatlock.catalog.config;

import com.seatlock.catalog.api.dto.MovieRequest;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.ScreenRequest;
import com.seatlock.catalog.api.dto.ScreenResponse;
import com.seatlock.catalog.api.dto.SeatLayoutRequest;
import com.seatlock.catalog.api.dto.ShowRequest;
import com.seatlock.catalog.api.dto.TheatreRequest;
import com.seatlock.catalog.api.dto.TheatreResponse;
import com.seatlock.catalog.repository.MovieRepository;
import com.seatlock.catalog.service.CatalogTime;
import com.seatlock.catalog.service.MovieService;
import com.seatlock.catalog.service.ShowService;
import com.seatlock.catalog.service.TheatreService;
import com.seatlock.common.catalog.SeatCategory;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/**
 * Demo data for local runs and presentations: 10 movies, 4 theatres in 3 cities, 2 screens each with seat layouts,
 * and 3 shows a day per screen for the next 7 days. Active only with the {@code demo} Spring profile
 * ({@code SPRING_PROFILES_ACTIVE=demo}), so it can never touch a real environment by accident.
 *
 * <p>It goes through the services rather than the repositories, so demo data obeys the same rules as admin input
 * (prices cover the layout, no overlapping shows). It is idempotent: if any movie exists it does nothing, so
 * restarting the service (or a second replica starting) never duplicates the catalog. All titles and venues are
 * fictional.
 */
@Component
@Profile("demo")
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);

    static final int DAYS = 7;
    static final List<LocalTime> SLOTS = List.of(LocalTime.of(10, 0), LocalTime.of(14, 30), LocalTime.of(19, 0));

    private final MovieRepository movieRepository;
    private final MovieService movies;
    private final TheatreService theatres;
    private final ShowService shows;
    private final CatalogTime time;
    private final CatalogProperties properties;

    public DemoDataSeeder(MovieRepository movieRepository, MovieService movies, TheatreService theatres,
            ShowService shows, CatalogTime time, CatalogProperties properties) {
        this.movieRepository = movieRepository;
        this.movies = movies;
        this.theatres = theatres;
        this.shows = shows;
        this.time = time;
        this.properties = properties;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (movieRepository.count() > 0) {
            log.info("Demo data: catalog already has movies, skipping");
            return;
        }
        List<MovieResponse> createdMovies = demoMovies().stream().map(movies::create).toList();
        List<ScreenResponse> screens = new ArrayList<>();
        for (TheatreRequest theatre : demoTheatres()) {
            TheatreResponse created = theatres.create(theatre);
            screens.add(addScreen(created, "Audi 1", largeLayout()));
            screens.add(addScreen(created, "Audi 2", smallLayout()));
        }
        int showCount = scheduleShows(createdMovies, screens);
        log.info("Demo data: created {} movies, {} theatres, {} screens and {} shows",
                createdMovies.size(), demoTheatres().size(), screens.size(), showCount);
    }

    private ScreenResponse addScreen(TheatreResponse theatre, String name, SeatLayoutRequest layout) {
        ScreenResponse screen = theatres.addScreen(theatre.id(), new ScreenRequest(name));
        theatres.putLayout(theatre.id(), screen.id(), layout);
        return screen;
    }

    /** Rotates the movies across screens and slots so every movie plays somewhere every day. */
    private int scheduleShows(List<MovieResponse> createdMovies, List<ScreenResponse> screens) {
        LocalDate today = time.today();
        Instant earliest = time.now().plusSeconds(15 * 60);
        int count = 0;
        for (int day = 0; day < DAYS; day++) {
            for (int s = 0; s < screens.size(); s++) {
                for (int slot = 0; slot < SLOTS.size(); slot++) {
                    Instant start = today.plusDays(day).atTime(SLOTS.get(slot)).atZone(properties.timeZone())
                            .toInstant();
                    if (start.isBefore(earliest)) {
                        continue; // today's slots that have already passed
                    }
                    MovieResponse movie = createdMovies.get((s * SLOTS.size() + slot + day) % createdMovies.size());
                    boolean evening = slot == SLOTS.size() - 1;
                    shows.create(new ShowRequest(movie.id(), screens.get(s).id(), start, prices(evening)));
                    count++;
                }
            }
        }
        return count;
    }

    /** INR; evening shows cost a little more. */
    private static Map<SeatCategory, BigDecimal> prices(boolean evening) {
        return evening
                ? Map.of(SeatCategory.SILVER, new BigDecimal("220.00"), SeatCategory.GOLD, new BigDecimal("300.00"),
                        SeatCategory.RECLINER, new BigDecimal("550.00"))
                : Map.of(SeatCategory.SILVER, new BigDecimal("180.00"), SeatCategory.GOLD, new BigDecimal("250.00"),
                        SeatCategory.RECLINER, new BigDecimal("450.00"));
    }

    /** 10 rows × 17 grid columns, aisle at column 9 (8 seats a side): A–D SILVER, E–H GOLD, I–J RECLINER; 160 seats. */
    private static SeatLayoutRequest largeLayout() {
        List<SeatCategory> rows = new ArrayList<>();
        rows.addAll(Collections.nCopies(4, SeatCategory.SILVER));
        rows.addAll(Collections.nCopies(4, SeatCategory.GOLD));
        rows.addAll(Collections.nCopies(2, SeatCategory.RECLINER));
        return new SeatLayoutRequest(10, 17, rows, Set.of(9), List.of());
    }

    /**
     * 8 rows × 12 grid columns, aisle at column 7, a wheelchair space at row H col 1: A–C SILVER, D–F GOLD,
     * G–H RECLINER; 87 seats.
     */
    private static SeatLayoutRequest smallLayout() {
        List<SeatCategory> rows = new ArrayList<>();
        rows.addAll(Collections.nCopies(3, SeatCategory.SILVER));
        rows.addAll(Collections.nCopies(3, SeatCategory.GOLD));
        rows.addAll(Collections.nCopies(2, SeatCategory.RECLINER));
        return new SeatLayoutRequest(8, 12, rows, Set.of(7), List.of(new SeatLayoutRequest.Cell(8, 1)));
    }

    static List<TheatreRequest> demoTheatres() {
        return List.of(
                new TheatreRequest("Lotus Screens Andheri", "Mumbai", "Link Road, Andheri West, Mumbai 400053"),
                new TheatreRequest("Harbour Talkies", "Mumbai", "Marine Drive, Churchgate, Mumbai 400020"),
                new TheatreRequest("Deccan Picture House", "Pune", "FC Road, Shivajinagar, Pune 411004"),
                new TheatreRequest("Garden City Cinemas", "Bengaluru", "100 Feet Road, Indiranagar, Bengaluru 560038"));
    }

    static List<MovieRequest> demoMovies() {
        return List.of(
                movie("The Monsoon Heist",
                        "A crew of retired engineers plans one last job during Mumbai's wettest week.",
                        "Hindi", List.of("Thriller", "Comedy"), 142, "UA", 2026, 11, 14),
                movie("Orbit of Silence", "A lone technician on a failing space station hears a voice from Earth.",
                        "English", List.of("Sci-Fi", "Drama"), 128, "UA", 2026, 11, 28),
                movie("Ghats Express", "Strangers on an overnight train through the Western Ghats share one secret.",
                        "Marathi", List.of("Drama", "Mystery"), 118, "U", 2026, 10, 3),
                movie("Kaveri Rising", "A young swimmer from a river village trains for the national championship.",
                        "Kannada", List.of("Sports", "Drama"), 135, "U", 2026, 9, 19),
                movie("Neon Bazaar", "A street artist's murals start predicting crimes before they happen.",
                        "Hindi", List.of("Mystery", "Thriller"), 151, "A", 2026, 12, 1),
                movie("The Last Lighthouse", "An old keeper and a runaway girl guard the coast through a cyclone.",
                        "English", List.of("Adventure", "Family"), 109, "U", 2026, 8, 22),
                movie("Chennai Code", "Two rival programmers must team up when a bank's systems go dark.",
                        "Tamil", List.of("Action", "Thriller"), 160, "UA", 2026, 11, 7),
                movie("Mango Summer", "Three cousins spend a chaotic summer saving their grandmother's orchard.",
                        "Hindi", List.of("Comedy", "Family"), 124, "U", 2026, 5, 16),
                movie("Paper Kites", "A shy teacher and a radio host fall in love over anonymous letters.",
                        "Telugu", List.of("Romance", "Drama"), 137, "U", 2026, 2, 14),
                movie("Iron Monsoon", "A disaster-response unit races to evacuate a coastal city before the storm.",
                        "English", List.of("Action", "Adventure"), 174, "UA", 2026, 11, 21));
    }

    private static MovieRequest movie(String title, String description, String language, List<String> genres,
            int minutes, String rating, int year, int month, int day) {
        return new MovieRequest(title, description, language, genres, minutes, rating, LocalDate.of(year, month, day));
    }
}
