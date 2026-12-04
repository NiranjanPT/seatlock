package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.service.HoldSweepScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/** With default settings the sweeper is scheduled, at the configured interval. */
class SchedulingIT extends AbstractIntegrationTest {

    @Autowired
    ScheduledTaskHolder scheduledTasks;

    @Test
    void theExpiredHoldSweeperIsScheduled() {
        assertThat(scheduledTasks.getScheduledTasks())
                .map(scheduled -> scheduled.getTask())
                .filteredOn(task -> task.toString().contains(HoldSweepScheduler.class.getName() + ".sweep"))
                .singleElement()
                .isInstanceOfSatisfying(FixedDelayTask.class,
                        task -> assertThat(task.getIntervalDuration()).hasSeconds(10));
    }
}
