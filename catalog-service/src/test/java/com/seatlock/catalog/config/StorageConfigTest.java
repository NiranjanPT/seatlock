package com.seatlock.catalog.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URL;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/** Presigned URLs carry the browser-facing endpoint; the service's own S3 calls keep the internal one. */
class StorageConfigTest {

    private final StorageConfig config = new StorageConfig();

    private static StorageProperties properties(String endpoint, String publicEndpoint) {
        return new StorageProperties(endpoint, publicEndpoint, "posters", "us-east-1", true, "key", "secret",
                Duration.ofMinutes(10), Duration.ofMinutes(15), DataSize.ofMegabytes(5));
    }

    private URL presignedGet(StorageProperties properties) {
        try (S3Presigner presigner = config.s3Presigner(properties)) {
            return presigner.presignGetObject(request -> request
                    .signatureDuration(Duration.ofMinutes(1))
                    .getObjectRequest(get -> get.bucket("posters").key("movies/1/a.png"))).url();
        }
    }

    @Test
    void presignedUrlsUseThePublicEndpointWhenSet() {
        URL url = presignedGet(properties("http://minio:9000", "http://localhost:9002"));

        assertThat(url.getHost()).isEqualTo("localhost");
        assertThat(url.getPort()).isEqualTo(9002);
        assertThat(url.getPath()).isEqualTo("/posters/movies/1/a.png");
    }

    @Test
    void withoutAPublicEndpointPresignedUrlsUseTheServiceEndpoint() {
        URL url = presignedGet(properties("http://localhost:9002", ""));

        assertThat(url.getHost()).isEqualTo("localhost");
        assertThat(url.getPort()).isEqualTo(9002);
    }

    @Test
    void theServiceItselfKeepsTheInternalEndpoint() {
        StorageProperties properties = properties("http://minio:9000", "http://localhost:9002");

        try (var s3 = config.s3Client(properties)) {
            assertThat(s3.serviceClientConfiguration().endpointOverride()).hasValueSatisfying(
                    uri -> assertThat(uri.toString()).isEqualTo("http://minio:9000"));
        }
    }
}
