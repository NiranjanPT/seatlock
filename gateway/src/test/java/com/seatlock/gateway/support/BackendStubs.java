package com.seatlock.gateway.support;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.verification.LoggedRequest;
import java.util.List;
import java.util.Map;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;

/**
 * Three WireMock servers standing in for auth, catalog and booking. Each answers any request with
 * {@code {"service":"<name>"}}, and records what it received, so tests can prove which backend a path reached and
 * exactly which headers the gateway forwarded.
 *
 * <p>Started once per JVM and shared by every test context; tests call {@link #reset()} before each test.
 */
@TestConfiguration(proxyBeanMethods = false)
public class BackendStubs {

    public static final String AUTH = "auth";
    public static final String CATALOG = "catalog";
    public static final String BOOKING = "booking";

    private static final Map<String, WireMockServer> SERVERS = Map.of(
            AUTH, start(), CATALOG, start(), BOOKING, start());

    @Bean
    DynamicPropertyRegistrar backendUrls() {
        return registry -> {
            registry.add("seatlock.gateway.routes.auth-service-url", () -> server(AUTH).baseUrl());
            registry.add("seatlock.gateway.routes.catalog-service-url", () -> server(CATALOG).baseUrl());
            registry.add("seatlock.gateway.routes.booking-service-url", () -> server(BOOKING).baseUrl());
        };
    }

    public static WireMockServer server(String service) {
        return SERVERS.get(service);
    }

    /** Clears recorded requests and custom stubs, then installs the default "answer with my name" stub. */
    public static void reset() {
        SERVERS.forEach((name, server) -> {
            server.resetAll();
            server.stubFor(any(anyUrl()).atPriority(100)
                    .willReturn(okJson("{\"service\":\"" + name + "\"}")));
        });
    }

    /** Everything one backend received since the last reset. */
    public static List<LoggedRequest> requests(String service) {
        return server(service).findAll(anyRequestedFor(anyUrl()));
    }

    /** Total requests received by all three backends since the last reset. */
    public static int totalRequests() {
        return SERVERS.keySet().stream().mapToInt(name -> requests(name).size()).sum();
    }

    private static WireMockServer start() {
        WireMockServer server = new WireMockServer(options().dynamicPort());
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(server::stop));
        return server;
    }
}
