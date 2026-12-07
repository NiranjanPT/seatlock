package com.seatlock.catalog.service;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.seatlock.catalog.config.StorageProperties;
import java.time.Duration;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;

/**
 * Old posters are deleted only after the database change that stopped referencing them has committed. The
 * transaction is simulated with Spring's {@link TransactionSynchronizationManager}, exactly what
 * {@code @Transactional} drives in the running service.
 */
class PosterObjectsTest {

    private final S3Client s3 = mock(S3Client.class);
    private final PosterObjects objects = new PosterObjects(s3, new StorageProperties(
            null, null, "posters", "us-east-1", true, null, null, Duration.ofMinutes(10), Duration.ofMinutes(15),
            DataSize.ofMegabytes(5)));

    @AfterEach
    void endTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void insideATransactionTheDeleteWaitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        objects.deleteAfterCommit("movies/1/old.png");
        verify(s3, never()).deleteObject(anyDeleteRequest());

        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        verify(s3).deleteObject(anyDeleteRequest());
    }

    @Test
    void aRolledBackTransactionDeletesNothing() {
        TransactionSynchronizationManager.initSynchronization();

        objects.deleteAfterCommit("movies/1/old.png");
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verify(s3, never()).deleteObject(anyDeleteRequest());
    }

    @Test
    void anObjectMadeForARolledBackChangeIsDeleted() {
        TransactionSynchronizationManager.initSynchronization();

        objects.deleteAfterRollback("movies/1/copy.png");
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        verify(s3).deleteObject(anyDeleteRequest());
    }

    @Test
    void anObjectMadeForACommittedChangeStays() {
        TransactionSynchronizationManager.initSynchronization();

        objects.deleteAfterRollback("movies/1/copy.png");
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));

        verify(s3, never()).deleteObject(anyDeleteRequest());
    }

    @Test
    void withoutATransactionTheDeleteIsImmediate() {
        objects.deleteAfterCommit("movies/1/old.png");

        verify(s3).deleteObject(anyDeleteRequest());
    }

    @Test
    void aFailedDeleteIsLoggedNotThrown() {
        when(s3.deleteObject(anyDeleteRequest())).thenThrow(SdkClientException.create("MinIO is down"));

        // the delete was attempted and its failure was swallowed (logged), not thrown
        assertThatCode(() -> objects.deleteNow("movies/1/old.png")).doesNotThrowAnyException();
        verify(s3).deleteObject(anyDeleteRequest());
    }

    @SuppressWarnings("unchecked")
    private static Consumer<DeleteObjectRequest.Builder> anyDeleteRequest() {
        return any(Consumer.class);
    }
}
