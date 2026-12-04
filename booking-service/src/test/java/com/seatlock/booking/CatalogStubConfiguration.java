package com.seatlock.booking;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistrar;
import tools.jackson.databind.json.JsonMapper;

/**
 * A WireMock server on a random port in place of catalog-service (the ITs never start the real one), and
 * {@code seatlock.catalog.base-url} pointed at it.
 */
@TestConfiguration(proxyBeanMethods = false)
public class CatalogStubConfiguration {

    @Bean(destroyMethod = "stop")
    WireMockServer catalogWireMock() {
        WireMockServer server = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        server.start();
        return server;
    }

    @Bean
    DynamicPropertyRegistrar catalogBaseUrl(WireMockServer catalogWireMock) {
        return registry -> registry.add("seatlock.catalog.base-url", catalogWireMock::baseUrl);
    }

    @Bean
    CatalogStub catalogStub(WireMockServer catalogWireMock, JsonMapper jsonMapper) {
        return new CatalogStub(catalogWireMock, jsonMapper);
    }
}
