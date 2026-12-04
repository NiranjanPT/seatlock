package com.seatlock.catalog.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;
import org.springframework.validation.annotation.Validated;

/**
 * {@code seatlock.storage.s3.*}: where posters live. The same code talks to MinIO locally and to AWS S3 in the cloud;
 * only these settings differ.
 *
 * @param endpoint       S3 API URL this service calls, e.g. {@code http://localhost:9002} for MinIO; blank means AWS's
 *                       own endpoint
 * @param publicEndpoint S3 API URL as the <em>browser</em> reaches it, used only for presigned URLs; blank means the
 *                       same as {@code endpoint}. They differ when catalog runs in a container or cluster: it calls
 *                       {@code http://minio:9000}, a name the browser cannot resolve, while the browser uploads to
 *                       {@code http://localhost:9002} or the ingress host. The host is part of the signature, so the
 *                       URL cannot be rewritten afterwards.
 * @param pathStyle      {@code http://host/bucket/key} URLs (MinIO) instead of {@code http://bucket.host/key}
 * @param accessKey      blank means the AWS default credentials chain (IAM role, env, profile)
 * @param uploadUrlTtl   how long a presigned upload (PUT) URL stays valid
 * @param downloadUrlTtl how long a presigned download (GET) URL stays valid
 * @param maxPosterSize  largest accepted poster; checked when the upload is confirmed
 */
@Validated
@ConfigurationProperties("seatlock.storage.s3")
public record StorageProperties(
        String endpoint,
        String publicEndpoint,
        @NotBlank String bucket,
        @NotBlank String region,
        boolean pathStyle,
        String accessKey,
        String secretKey,
        @NotNull Duration uploadUrlTtl,
        @NotNull Duration downloadUrlTtl,
        @NotNull DataSize maxPosterSize) {

    /** Keeps the secret key out of logs and error messages that print this record. */
    @Override
    public String toString() {
        return "StorageProperties[endpoint=" + endpoint + ", publicEndpoint=" + publicEndpoint + ", bucket=" + bucket + ", region=" + region
                + ", pathStyle=" + pathStyle + ", accessKey=" + accessKey + ", secretKey=***]";
    }

    /** The endpoint presigned URLs are built for: {@code publicEndpoint} if set, else {@code endpoint}. */
    public String presignEndpoint() {
        return publicEndpoint != null && !publicEndpoint.isBlank() ? publicEndpoint : endpoint;
    }
}
