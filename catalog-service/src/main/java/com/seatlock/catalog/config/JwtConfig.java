package com.seatlock.catalog.config;

import com.seatlock.common.security.jwt.JwtService;
import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the framework-neutral {@link JwtService} from {@code common} into Spring (same as auth-service). */
@Configuration(proxyBeanMethods = false)
public class JwtConfig {

    /** One time source for the whole service, so tests can replace it with a fixed clock. */
    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    JwtService jwtService(JwtProperties properties, Clock clock) {
        return new JwtService(properties.secret(), properties.issuer(), properties.accessTokenTtl(), clock);
    }
}
