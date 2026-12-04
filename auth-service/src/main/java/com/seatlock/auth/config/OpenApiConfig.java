package com.seatlock.auth.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI document metadata, plus the bearer-token scheme that Swagger UI's "Authorize" button uses.
 *
 * <p>The server URL is relative ({@code /}): "Try it out" then calls the origin that served the docs. Through the
 * gateway's aggregated Swagger UI that is the gateway (CORS, JWT check and rate limits included), directly on the
 * service it is the service. springdoc would otherwise put the service's own host and port here, which a browser at
 * the gateway cannot (and should not) call.
 */
@Configuration(proxyBeanMethods = false)
public class OpenApiConfig {

    public static final String BEARER_AUTH = "bearerAuth";

    @Bean
    OpenAPI authServiceOpenApi() {
        return new OpenAPI()
                .info(new Info()
                        .title("SeatLock Auth API")
                        .version("v1")
                        .description("Registration, login, rotating refresh tokens and the current user's profile."))
                .components(new Components().addSecuritySchemes(BEARER_AUTH, new SecurityScheme()
                        .type(SecurityScheme.Type.HTTP)
                        .scheme("bearer")
                        .bearerFormat("JWT")))
                .servers(List.of(new Server().url("/").description("The origin serving these docs")));
    }
}
