package com.seatlock.catalog.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URL;
import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Presigned URLs carry the browser-facing endpoint; the service's own S3 calls keep the internal one.
 *
 * <p>In containers catalog reaches MinIO as {@code minio:9000}, but the browser needs {@code localhost:9002}. SigV4 signs
 * the {@code host} header, so a URL signed for one host is rejected (403 SignatureDoesNotMatch) when sent to the other:
 * the presigner must sign for the public host. Presigning is pure local signing (an HMAC over the request, no network
 * call), so the public host never has to be reachable from inside the container.
 */
class StorageConfigTest {

    private final StorageConfig config = new StorageConfig();

    private static StorageProperties properties(String endpoint, String publicEndpoint) {
        return new StorageProperties(endpoint, publicEndpoint, "posters", "us-east-1", true, "key", "secret",
                Duration.ofMinutes(10), Duration.ofMinutes(15), DataSize.ofMegabytes(5));
    }

    /** Real S3 as on AWS: a regional bucket, virtual-hosted style, no endpoint override */
    private static StorageProperties awsProperties(String publicEndpoint) {
        return new StorageProperties("", publicEndpoint, "seatlock-posters-969788248493", "ap-southeast-2", false,
                "key", "secret", Duration.ofMinutes(10), Duration.ofMinutes(15), DataSize.ofMegabytes(5));
    }

    private URL presignedPut(StorageProperties properties) {
        try (S3Presigner presigner = config.s3Presigner(properties)) {
            return presigner.presignPutObject(request -> request
                    .signatureDuration(Duration.ofMinutes(1))
                    .putObjectRequest(put -> put.bucket(properties.bucket()).key("uploads/1/a.png")
                            .contentType("image/png")))
                    .url();
        }
    }

    @Test
    void onRealS3WithoutAnOverrideTheUrlIsTheBucketsOwnVirtualHost() {
        URL url = presignedPut(awsProperties(""));

        // The host the browser must be allowed to reach (CSP connect-src, bucket CORS): exactly the bucket's host
        assertThat(url.getHost()).isEqualTo("seatlock-posters-969788248493.s3.ap-southeast-2.amazonaws.com");
        assertThat(url.getPath()).isEqualTo("/uploads/1/a.png");
        assertThat(url.getQuery()).containsPattern("X-Amz-SignedHeaders=[^&]*host");
    }

    @Test
    void givingTheBucketHostAsAnOverrideWouldDoubleTheBucketName() {
        // Why the chart passes catalog NO public endpoint on real S3 (P16 F9): with virtual-hosted style the SDK puts
        // the bucket in front of whatever host it is given, so the bucket's own host becomes <bucket>.<bucket>.s3...
        URL url = presignedPut(awsProperties("https://seatlock-posters-969788248493.s3.ap-southeast-2.amazonaws.com"));

        assertThat(url.getHost()).startsWith("seatlock-posters-969788248493.seatlock-posters-969788248493.");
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
    void presignedUploadUrlsUseThePublicEndpointAndSignTheHost() {
        URL url;
        try (S3Presigner presigner = config.s3Presigner(properties("http://minio:9000", "http://localhost:9002"))) {
            url = presigner.presignPutObject(request -> request
                    .signatureDuration(Duration.ofMinutes(1))
                    .putObjectRequest(put -> put.bucket("posters").key("movies/1/a.png").contentType("image/png")))
                    .url();
        }

        assertThat(url.getHost()).isEqualTo("localhost");
        assertThat(url.getPort()).isEqualTo(9002);
        assertThat(url.getPath()).isEqualTo("/posters/movies/1/a.png");
        // The host is part of the signature: this URL only works against localhost:9002
        assertThat(url.getQuery()).containsPattern("X-Amz-SignedHeaders=[^&]*host");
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
