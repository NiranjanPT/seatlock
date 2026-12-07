package com.seatlock.catalog.service;

import com.seatlock.catalog.api.MovieMapper;
import com.seatlock.catalog.api.dto.MovieResponse;
import com.seatlock.catalog.api.dto.PosterUploadResponse;
import com.seatlock.catalog.config.CacheNames;
import com.seatlock.catalog.config.StorageProperties;
import com.seatlock.catalog.domain.Movie;
import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.PresignedPutObjectRequest;

/**
 * Movie posters in S3/MinIO, uploaded and downloaded by the browser through presigned URLs, so this service never
 * streams image bytes.
 *
 * <ol>
 *   <li><b>Upload URL:</b> the admin asks for a URL for one content type; we presign a {@code PUT} to a fresh key
 *       {@code uploads/{movieId}/{uuid}.{ext}}. The signature covers the Content-Type, so the upload must use it.</li>
 *   <li><b>Confirm:</b> a presigned PUT cannot limit the size or prove the upload happened, so the admin confirms the
 *       key and we {@code HEAD} the object: it must exist, belong to this movie, be an allowed type and not exceed the
 *       size limit. Only then is it copied (server-side, no bytes through this service) to its final key
 *       {@code movies/{movieId}/{uuid}.{ext}} and the movie points at that; the upload and the previous poster are
 *       deleted after the commit ({@link PosterObjects}).</li>
 *   <li><b>Download:</b> {@code GET /api/v1/movies/{id}/poster} redirects to a short-lived presigned GET. The bucket
 *       stays private, and cached movie JSON holds only that stable API path, never an expiring URL.</li>
 * </ol>
 *
 * <p><b>Why two prefixes:</b> an upload that is never confirmed (the admin closed the tab, the confirm was rejected and
 * its delete failed) is garbage nothing references. Everything under {@code uploads/} is by definition unconfirmed, so
 * a bucket lifecycle rule can expire that prefix after a day (Terraform, {@code infra/terraform}), while confirmed
 * posters under {@code movies/} are never touched by it.
 */
@Service
public class PosterService {

    /** Allowed content types and the file extension used in the key. */
    static final Map<String, String> ALLOWED_TYPES = Map.of(
            "image/jpeg", "jpg",
            "image/png", "png",
            "image/webp", "webp");

    private final MovieService movies;
    private final MovieMapper mapper;
    private final S3Client s3;
    private final S3Presigner presigner;
    private final StorageProperties properties;
    private final PosterObjects objects;

    public PosterService(MovieService movies, MovieMapper mapper, S3Client s3, S3Presigner presigner,
            StorageProperties properties, PosterObjects objects) {
        this.movies = movies;
        this.mapper = mapper;
        this.s3 = s3;
        this.presigner = presigner;
        this.properties = properties;
        this.objects = objects;
    }

    @Transactional(readOnly = true)
    public PosterUploadResponse createUploadUrl(UUID movieId, String contentType) {
        movies.find(movieId);
        String type = contentType.trim().toLowerCase(Locale.ROOT);
        String extension = ALLOWED_TYPES.get(type);
        if (extension == null) {
            throw invalid("Unsupported poster type '" + contentType + "'; use one of " + ALLOWED_TYPES.keySet() + ".");
        }
        String key = uploadPrefix(movieId) + UUID.randomUUID() + "." + extension;

        PresignedPutObjectRequest presigned = presigner.presignPutObject(request -> request
                .signatureDuration(properties.uploadUrlTtl())
                .putObjectRequest(put -> put.bucket(properties.bucket()).key(key).contentType(type)));
        return new PosterUploadResponse(presigned.url().toString(), "PUT", Map.of("Content-Type", type), key,
                presigned.expiration());
    }

    /** Points the movie at an uploaded object after checking it really is a valid poster of this movie. */
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheNames.MOVIE, key = "#movieId"),
            @CacheEvict(cacheNames = {CacheNames.MOVIES, CacheNames.SHOW}, allEntries = true)})
    public MovieResponse confirm(UUID movieId, String key) {
        Movie movie = movies.find(movieId);
        if (!key.startsWith(uploadPrefix(movieId)) || key.contains("..")) {
            throw invalid("The key does not belong to movie " + movieId + ".");
        }
        String posterKey = posterPrefix(movieId) + key.substring(uploadPrefix(movieId).length());
        if (posterKey.equals(movie.getPosterKey())) {
            return mapper.toResponse(movie); // confirmed already (a retried request): same answer, nothing to do
        }
        HeadObjectResponse head = head(key);
        if (!ALLOWED_TYPES.containsKey(String.valueOf(head.contentType()).toLowerCase(Locale.ROOT))) {
            objects.deleteNow(key); // rejected: nothing references it
            throw invalid("The uploaded object is not a JPEG, PNG or WebP image.");
        }
        if (head.contentLength() > properties.maxPosterSize().toBytes()) {
            objects.deleteNow(key); // rejected: nothing references it
            throw invalid("The poster is larger than " + properties.maxPosterSize().toKilobytes() + " KB.");
        }

        s3.copyObject(request -> request
                .sourceBucket(properties.bucket()).sourceKey(key)
                .destinationBucket(properties.bucket()).destinationKey(posterKey));
        // If this transaction rolls back, no row points at the copy: remove it (the upload stays for a retry)
        objects.deleteAfterRollback(posterKey);
        objects.deleteAfterCommit(key);

        String previous = movie.getPosterKey();
        movie.setPosterKey(posterKey);
        if (previous != null) {
            // Only once the movie points at the new key for good: on a rollback the old poster must still exist
            objects.deleteAfterCommit(previous);
        }
        return mapper.toResponse(movie);
    }

    /** Removes the poster; the object goes only after commit, so a rollback leaves the movie's poster intact. */
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = CacheNames.MOVIE, key = "#movieId"),
            @CacheEvict(cacheNames = {CacheNames.MOVIES, CacheNames.SHOW}, allEntries = true)})
    public void remove(UUID movieId) {
        Movie movie = movies.find(movieId);
        String key = movie.getPosterKey();
        if (key == null) {
            throw new ResourceNotFoundException("Poster of movie", movieId);
        }
        movie.setPosterKey(null);
        objects.deleteAfterCommit(key);
    }

    /**
     * Safety margin between the end of a cached poster redirect and the expiry of the presigned URL inside it: a browser
     * that follows its cached redirect in the last second must still get a URL that is valid while the image loads, even
     * with some clock difference between this service, the browser and S3.
     */
    public static final Duration REDIRECT_CACHE_MARGIN = Duration.ofMinutes(1);

    /**
     * How long a browser may reuse the poster redirect: the presigned URL's lifetime minus {@link
     * #REDIRECT_CACHE_MARGIN} (15 min → 14 min). Zero or negative means "do not cache".
     */
    public Duration redirectMaxAge() {
        return properties.downloadUrlTtl().minus(REDIRECT_CACHE_MARGIN);
    }

    /** A short-lived presigned GET URL for the movie's poster. */
    @Transactional(readOnly = true)
    public URI downloadUrl(UUID movieId) {
        Movie movie = movies.find(movieId);
        if (movie.getPosterKey() == null) {
            throw new ResourceNotFoundException("Poster of movie", movieId);
        }
        return URI.create(presigner.presignGetObject(request -> request
                        .signatureDuration(properties.downloadUrlTtl())
                        .getObjectRequest(get -> get.bucket(properties.bucket()).key(movie.getPosterKey())))
                .url().toString());
    }

    private HeadObjectResponse head(String key) {
        try {
            return s3.headObject(request -> request.bucket(properties.bucket()).key(key));
        } catch (NoSuchKeyException e) {
            throw invalid("Nothing has been uploaded to this key yet (or the upload URL expired).");
        } catch (S3Exception e) {
            if (e.statusCode() == 404) {
                throw invalid("Nothing has been uploaded to this key yet (or the upload URL expired).");
            }
            throw e;
        }
    }

    /** Where the browser uploads: unconfirmed until {@link #confirm}, expired by the bucket's lifecycle rule. */
    static String uploadPrefix(UUID movieId) {
        return "uploads/" + movieId + "/";
    }

    /** Where confirmed posters live. */
    static String posterPrefix(UUID movieId) {
        return "movies/" + movieId + "/";
    }

    private static InvalidRequestException invalid(String detail) {
        return new InvalidRequestException("invalid-poster", "Invalid poster", detail);
    }
}
