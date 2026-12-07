package com.seatlock.catalog;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.PosterConfirmRequest;
import com.seatlock.catalog.api.dto.PosterUploadRequest;
import com.seatlock.catalog.api.dto.PosterUploadResponse;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;

/**
 * The poster flow end to end against a real MinIO ({@code seatlock/minio}): get a presigned URL, upload the bytes
 * straight to MinIO the way a browser would, confirm, then follow the public redirect to download them again.
 */
class PosterUploadIT extends AbstractIntegrationTest {

    /** Starts with the PNG signature; MinIO does not inspect the bytes, the declared Content-Type is what counts. */
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 1, 2, 3, 4};

    @Autowired
    private S3Client s3;

    private final HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();

    @BeforeEach
    void createBucket() {
        if (s3.listBuckets().buckets().stream().noneMatch(bucket -> bucket.name().equals("posters"))) {
            s3.createBucket(request -> request.bucket("posters"));
        }
    }

    private PosterUploadResponse uploadUrl(UUID movieId, String contentType) {
        return client.post().uri("/api/v1/movies/{id}/poster/upload-url", movieId)
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new PosterUploadRequest(contentType))
                .exchange()
                .expectStatus().isOk()
                .expectBody(PosterUploadResponse.class).returnResult().getResponseBody();
    }

    /** The browser's part: PUT the bytes to the presigned URL. */
    private int put(PosterUploadResponse upload, String contentType, byte[] body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(upload.uploadUrl()))
                .header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
    }

    /** The admin's step 2: confirm the uploaded key. */
    private RestTestClient.ResponseSpec confirm(UUID movieId, String key) {
        return client.put().uri("/api/v1/movies/{id}/poster", movieId)
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new PosterConfirmRequest(key))
                .exchange();
    }

    @Test
    void uploadConfirmAndDownloadThroughTheRedirect() throws Exception {
        MovieResponse movie = createMovie();
        assertThat(movie.posterUrl()).isNull();

        PosterUploadResponse upload = uploadUrl(movie.id(), "image/png");
        assertThat(upload.method()).isEqualTo("PUT");
        // Unconfirmed uploads have their own prefix, which the bucket's lifecycle rule expires
        assertThat(upload.key()).startsWith("uploads/" + movie.id() + "/").endsWith(".png");
        assertThat(upload.headers()).containsEntry("Content-Type", "image/png");
        assertThat(upload.uploadUrl()).contains("X-Amz-Signature=");
        assertThat(put(upload, "image/png", PNG)).isEqualTo(200);

        String posterUrl = posterUrlOf(movie.id(), upload.key());
        confirm(movie.id(), upload.key())
                .expectStatus().isOk()
                .expectBody().jsonPath("$.posterUrl").isEqualTo(posterUrl);
        // Confirmed = copied to movies/ (same name), and the upload is gone
        assertThat(s3.headObject(r -> r.bucket("posters").key(posterKeyOf(upload.key()))).contentType())
                .isEqualTo("image/png");
        assertThatThrownBy(() -> s3.headObject(r -> r.bucket("posters").key(upload.key())))
                .isInstanceOf(NoSuchKeyException.class);
        // A retried confirm (e.g. the response was lost) gets the same answer, although the upload is gone now
        confirm(movie.id(), upload.key())
                .expectStatus().isOk()
                .expectBody().jsonPath("$.posterUrl").isEqualTo(posterUrl);

        // Public: no token needed to see a poster; the ?v= version is ignored by the redirect
        client.get().uri("/api/v1/movies/{id}", movie.id()).exchange()
                .expectBody().jsonPath("$.posterUrl").isEqualTo(posterUrl);
        HttpResponse<Void> redirect = http.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + posterUrl)).build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(redirect.statusCode()).isEqualTo(302);
        // Reusable for the URL's 15 min minus the 1 min margin, by the browser only (the URL is signed)
        assertThat(redirect.headers().firstValue("Cache-Control")).hasValue("max-age=840, private");
        String location = redirect.headers().firstValue("Location").orElseThrow();
        HttpResponse<byte[]> image = http.send(HttpRequest.newBuilder(URI.create(location)).build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(image.statusCode()).isEqualTo(200);
        assertThat(Arrays.equals(image.body(), PNG)).isTrue();
    }

    @Test
    void replacingThePosterDeletesTheOldObject() throws Exception {
        MovieResponse movie = createMovie();
        PosterUploadResponse first = uploadUrl(movie.id(), "image/png");
        put(first, "image/png", PNG);
        confirm(movie.id(), first.key()).expectStatus().isOk();

        PosterUploadResponse second = uploadUrl(movie.id(), "image/webp");
        put(second, "image/webp", PNG);
        confirm(movie.id(), second.key()).expectStatus().isOk()
                // A new poster, a new URL: browsers do not show the old one from their cached redirect
                .expectBody().jsonPath("$.posterUrl").isEqualTo(posterUrlOf(movie.id(), second.key()));
        assertThat(posterUrlOf(movie.id(), second.key())).isNotEqualTo(posterUrlOf(movie.id(), first.key()));

        assertThat(s3.headObject(r -> r.bucket("posters").key(posterKeyOf(second.key()))).contentType())
                .isEqualTo("image/webp");
        assertThatThrownBy(() -> s3.headObject(r -> r.bucket("posters").key(posterKeyOf(first.key()))))
                .isInstanceOf(NoSuchKeyException.class);
    }

    @Test
    void removingThePosterDeletesTheObjectAfterCommit() throws Exception {
        MovieResponse movie = createMovie();
        PosterUploadResponse upload = uploadUrl(movie.id(), "image/png");
        put(upload, "image/png", PNG);
        confirm(movie.id(), upload.key()).expectStatus().isOk();
        // Cache the movie, so the test also proves the removal evicts it
        client.get().uri("/api/v1/movies/{id}", movie.id()).exchange().expectStatus().isOk();

        client.delete().uri("/api/v1/movies/{id}/poster", movie.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isNoContent();

        client.get().uri("/api/v1/movies/{id}", movie.id()).exchange()
                .expectBody().jsonPath("$.posterUrl").isEmpty();
        client.get().uri("/api/v1/movies/{id}/poster", movie.id()).exchange().expectStatus().isNotFound();
        assertThatThrownBy(() -> s3.headObject(r -> r.bucket("posters").key(posterKeyOf(upload.key()))))
                .isInstanceOf(NoSuchKeyException.class);
        // Nothing left to remove
        client.delete().uri("/api/v1/movies/{id}/poster", movie.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void removingAPosterNeedsTheAdminRole() {
        UUID movieId = createMovie().id();
        client.delete().uri("/api/v1/movies/{id}/poster", movieId).exchange().expectStatus().isUnauthorized();
        client.delete().uri("/api/v1/movies/{id}/poster", movieId)
                .header(HttpHeaders.AUTHORIZATION, bearer(userToken()))
                .exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void deletingAMovieDeletesItsPoster() throws Exception {
        MovieResponse movie = createMovie();
        PosterUploadResponse upload = uploadUrl(movie.id(), "image/png");
        put(upload, "image/png", PNG);
        confirm(movie.id(), upload.key()).expectStatus().isOk();

        client.delete().uri("/api/v1/movies/{id}", movie.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .exchange()
                .expectStatus().isNoContent();

        assertThatThrownBy(() -> s3.headObject(r -> r.bucket("posters").key(posterKeyOf(upload.key()))))
                .isInstanceOf(NoSuchKeyException.class);
    }

    @Test
    void aConfirmedPosterKeyCannotBeConfirmedAgainAsAnUpload() throws Exception {
        MovieResponse movie = createMovie();
        PosterUploadResponse upload = uploadUrl(movie.id(), "image/png");
        put(upload, "image/png", PNG);
        confirm(movie.id(), upload.key()).expectStatus().isOk();

        // Only uploads/ keys are accepted: a final key (or anything else) is not an upload of this movie
        confirm(movie.id(), posterKeyOf(upload.key()))
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").value(d -> assertThat((String) d).contains("does not belong"));
    }

    @Test
    void uploadMustUseTheSignedContentType() throws Exception {
        MovieResponse movie = createMovie();
        PosterUploadResponse upload = uploadUrl(movie.id(), "image/png");

        // The Content-Type is part of the signature: a different one is rejected by MinIO/S3 itself
        assertThat(put(upload, "text/html", PNG)).isEqualTo(403);
    }

    @Test
    void unsupportedContentTypeIsRejected() {
        MovieResponse movie = createMovie();

        client.post().uri("/api/v1/movies/{id}/poster/upload-url", movie.id())
                .header(HttpHeaders.AUTHORIZATION, bearer(adminToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new PosterUploadRequest("image/svg+xml"))
                .exchange()
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:invalid-poster");
    }

    @Test
    void confirmingWithoutAnUploadOrWithAnotherMoviesKeyIsRejected() {
        MovieResponse movie = createMovie();
        MovieResponse other = createMovie();
        PosterUploadResponse upload = uploadUrl(movie.id(), "image/jpeg"); // never uploaded

        confirm(movie.id(), upload.key())
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.type").isEqualTo("urn:seatlock:problem:invalid-poster");
        confirm(other.id(), upload.key())
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").value(d -> assertThat((String) d).contains("does not belong"));
    }

    @Test
    void posterOverTheSizeLimitIsRejectedAndDeleted() throws Exception {
        MovieResponse movie = createMovie();
        PosterUploadResponse upload = uploadUrl(movie.id(), "image/png");
        put(upload, "image/png", new byte[11 * 1024]); // test limit is 10 KB

        confirm(movie.id(), upload.key())
                .expectStatus().isBadRequest()
                .expectBody().jsonPath("$.detail").value(d -> assertThat((String) d).contains("larger than"));
        assertThatThrownBy(() -> s3.headObject(r -> r.bucket("posters").key(upload.key())))
                .isInstanceOf(NoSuchKeyException.class);
    }

    @Test
    void movieWithoutAPosterHasNoRedirect() {
        client.get().uri("/api/v1/movies/{id}/poster", createMovie().id())
                .exchange()
                .expectStatus().isNotFound();
    }

    @Test
    void userRoleCannotRequestUploadUrls() {
        client.post().uri("/api/v1/movies/{id}/poster/upload-url", createMovie().id())
                .header(HttpHeaders.AUTHORIZATION, bearer(userToken()))
                .contentType(MediaType.APPLICATION_JSON)
                .body(new PosterUploadRequest("image/png"))
                .exchange()
                .expectStatus().isForbidden();
    }

    /** uploads/<movie>/<name> -> movies/<movie>/<name>: where a confirmed poster lives */
    private static String posterKeyOf(String uploadKey) {
        assertThat(uploadKey).startsWith("uploads/");
        return "movies/" + uploadKey.substring("uploads/".length());
    }

    /** {@code /api/v1/movies/<id>/poster?v=<uuid of the key>} */
    private static String posterUrlOf(UUID movieId, String key) {
        String name = key.substring(key.lastIndexOf('/') + 1);
        return "/api/v1/movies/" + movieId + "/poster?v=" + name.substring(0, name.lastIndexOf('.'));
    }
}
