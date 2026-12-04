package com.seatlock.gateway.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.gateway.config.Routes.Access;
import java.net.URI;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.http.HttpMethod;

class RoutesAccessTest {

    @Test
    void publicReadsAllowsOnlyGetAndHeadWithoutAToken() {
        assertThat(Access.PUBLIC_READS.requiresToken(HttpMethod.GET)).isFalse();
        assertThat(Access.PUBLIC_READS.requiresToken(HttpMethod.HEAD)).isFalse();
        assertThat(Access.PUBLIC_READS.requiresToken(HttpMethod.POST)).isTrue();
        assertThat(Access.PUBLIC_READS.requiresToken(HttpMethod.DELETE)).isTrue();
        assertThat(Access.PUBLIC.requiresToken(HttpMethod.POST)).isFalse();
        assertThat(Access.HANDSHAKE.requiresToken(HttpMethod.GET)).isFalse();
        assertThat(Access.AUTHENTICATED.requiresToken(HttpMethod.GET)).isTrue();
    }

    @Test
    void missingOrUnknownMetadataFallsBackToAuthenticated() {
        assertThat(Access.of(null)).isEqualTo(Access.AUTHENTICATED);
        assertThat(Access.of(route(Map.of()))).isEqualTo(Access.AUTHENTICATED);
        assertThat(Access.of(route(Map.of(Routes.ACCESS_METADATA, "public")))).isEqualTo(Access.AUTHENTICATED);
        assertThat(Access.of(route(Map.of(Routes.ACCESS_METADATA, "PUBLIC_READS")))).isEqualTo(Access.PUBLIC_READS);
    }

    private static Route route(Map<String, Object> metadata) {
        return Route.async().id("r").uri(URI.create("http://localhost")).predicate(exchange -> true)
                .metadata(metadata).build();
    }
}
