package com.seatlock.catalog.service;

import com.seatlock.catalog.config.StorageProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;

/**
 * Deletes poster objects from the bucket, and does it at the right moment.
 *
 * <p><b>Why after commit:</b> S3 is not part of the database transaction. Deleting a movie's old poster inside the
 * transaction that points the movie at the new one is a side effect that cannot be rolled back: if the commit then
 * fails (two admins confirming at once, so the {@code @Version} check refuses one), the row still points at the old
 * key, which no longer exists. {@link #deleteAfterCommit} waits until the row change is durable; if the transaction
 * rolls back, nothing is deleted. The same rule as cache evictions ({@code transactionAware()} in CacheConfig).
 *
 * <p><b>Why quietly:</b> a delete that fails only leaves an orphaned object (storage cost, no user impact), so it is
 * logged and never fails the request, which has already committed anyway.
 */
@Component
public class PosterObjects {

    private static final Logger log = LoggerFactory.getLogger(PosterObjects.class);

    private final S3Client s3;
    private final StorageProperties properties;

    public PosterObjects(S3Client s3, StorageProperties properties) {
        this.s3 = s3;
        this.properties = properties;
    }

    /** Deletes the object once the current transaction has committed; immediately when there is none. */
    public void deleteAfterCommit(String key) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            deleteNow(key);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                deleteNow(key);
            }
        });
    }

    /**
     * Deletes the object if the current transaction rolls back: an object created for a row change that did not happen
     * (the confirmed poster's copy) would otherwise be referenced by nothing. Nothing happens without a transaction.
     */
    public void deleteAfterRollback(String key) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    deleteNow(key);
                }
            }
        });
    }

    /** Deletes the object now, e.g. a just-uploaded object that nothing references because it was rejected. */
    public void deleteNow(String key) {
        try {
            s3.deleteObject(request -> request.bucket(properties.bucket()).key(key));
        } catch (SdkException e) {
            log.warn("Could not delete poster object {}: {}", key, e.getMessage());
        }
    }
}
