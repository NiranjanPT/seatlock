package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.ShowResponse;
import com.seatlock.catalog.domain.Movie;
import com.seatlock.catalog.domain.Screen;
import com.seatlock.catalog.domain.Show;
import com.seatlock.catalog.domain.Theatre;
import jakarta.persistence.EntityManager;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import org.hibernate.proxy.HibernateProxy;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Entity mutators must work when Hibernate hands out a proxy instead of the entity itself.
 *
 * <p>{@code Screen.theatre} and {@code Show.movie} are LAZY, so Hibernate represents them by a generated subclass of
 * the entity (a proxy) that loads the real row on first use and forwards every call to it. Within one persistence
 * context there is exactly one Java object per row, so once a proxy exists, {@code find} returns that same proxy.
 * A {@code final} method cannot be overridden, so the proxy cannot forward it: it runs on the proxy object's own
 * (unused) fields, the real entity stays unchanged, and the update is lost without any error. Sonar rule java:S8947
 * flags exactly this; these tests prove the mutators reach the database through a proxy (they failed while
 * {@code update}/{@code reschedule} were {@code final}).
 */
class EntityProxyUpdateIT extends AbstractIntegrationTest {

    @Autowired
    private EntityManager em;

    @Autowired
    private TransactionTemplate tx;

    @Test
    void aTheatreReachedThroughALazyScreenIsUpdated() {
        Venue venue = createVenue("Proxyville " + unique());

        tx.executeWithoutResult(status -> {
            Screen screen = em.find(Screen.class, venue.screen().id());          // creates the Theatre proxy
            Theatre theatre = em.find(Theatre.class, venue.theatre().id());      // ... and find returns it
            assertThat(theatre).isSameAs(screen.getTheatre()).isInstanceOf(HibernateProxy.class);

            theatre.update("Renamed Theatre", "Renamed City", "2 New Street");
        });

        Theatre reloaded = tx.execute(status -> em.find(Theatre.class, venue.theatre().id()));
        assertThat(reloaded.getName()).isEqualTo("Renamed Theatre");
        assertThat(reloaded.getCity()).isEqualTo("Renamed City");
    }

    @Test
    void aMovieReachedThroughALazyShowIsUpdated() {
        Venue venue = createVenue("Proxyville " + unique());
        MovieResponse movie = createMovie();
        ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(5, 18));

        tx.executeWithoutResult(status -> {
            Show loaded = em.find(Show.class, show.id());                       // creates the Movie proxy
            Movie proxy = em.find(Movie.class, movie.id());                     // ... and find returns it
            assertThat(proxy).isSameAs(loaded.getMovie()).isInstanceOf(HibernateProxy.class);

            proxy.update("Renamed Movie", "Updated through a proxy.", "Hindi", List.of("Comedy"), 95, "U",
                    LocalDate.of(2026, 12, 1));
        });

        Movie reloaded = tx.execute(status -> em.find(Movie.class, movie.id()));
        assertThat(reloaded.getTitle()).isEqualTo("Renamed Movie");
        assertThat(reloaded.getLanguage()).isEqualTo("Hindi");
        assertThat(reloaded.getDurationMinutes()).isEqualTo(95);
    }

    @Test
    void aShowReferenceIsRescheduled() {
        Venue venue = createVenue("Proxyville " + unique());
        MovieResponse movie = createMovie();
        ShowResponse show = createShow(movie.id(), venue.screen().id(), localTime(6, 18));
        Instant newStart = localTime(7, 21);

        tx.executeWithoutResult(status -> {
            Show reference = em.getReference(Show.class, show.id());            // an uninitialised proxy
            assertThat(reference).isInstanceOf(HibernateProxy.class);

            reference.reschedule(em.find(Movie.class, movie.id()), em.find(Screen.class, venue.screen().id()),
                    newStart, ALL_PRICES);
        });

        Show reloaded = tx.execute(status -> em.find(Show.class, show.id()));
        assertThat(reloaded.getStartTime()).isEqualTo(newStart);
        assertThat(reloaded.getEndTime()).isEqualTo(newStart.plusSeconds(120 * 60L));
    }
}
