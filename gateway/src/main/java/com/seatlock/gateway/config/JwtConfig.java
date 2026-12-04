package com.seatlock.gateway.config;

import com.seatlock.common.security.jwt.JwtService;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the framework-neutral {@link JwtService} from {@code common} into the gateway, exactly as auth, catalog and
 * booking do. Because {@code common} has no Spring Web/WebFlux dependency, the same verification code runs in this
 * reactive gateway and in the servlet services.
 */
@Configuration(proxyBeanMethods = false)
public class JwtConfig {

    /** One time source for the whole gateway, so tests can replace it with a fixed clock. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    JwtService jwtService(JwtProperties properties, Clock clock) {
        return new JwtService(properties.secret(), properties.issuer(), properties.accessTokenTtl(), clock);
    }
}
