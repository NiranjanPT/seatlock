package com.seatlock.notification.config;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.notification.service.EventInProgressException;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.listener.ListenerExecutionFailedException;
import org.springframework.util.backoff.BackOff;
import org.springframework.util.backoff.FixedBackOff;

/** The "claimed by someone else" case gets its own backoff, even when Spring wraps the exception. */
class BackOffSelectionTest {

    private final BackOff inProgress = new FixedBackOff(20_000, 4);

    @Test
    void anInProgressEventGetsTheLongFixedBackOff() {
        Exception wrapped = new ListenerExecutionFailedException("listener failed",
                new EventInProgressException(UUID.randomUUID()));

        assertThat(KafkaConfig.backOffFor(wrapped, inProgress))
                .isSameAs(inProgress);
    }

    @Test
    void anythingElseUsesTheDefault() {
        Exception other = new ListenerExecutionFailedException("listener failed", new IllegalStateException("x"));

        assertThat(KafkaConfig.backOffFor(other, inProgress)).isNull();
    }
}
