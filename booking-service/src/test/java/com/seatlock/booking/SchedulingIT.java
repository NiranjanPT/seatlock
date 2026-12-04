package com.seatlock.booking;

import static org.assertj.core.api.Assertions.assertThat;

import com.seatlock.booking.service.HoldSweepScheduler;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.FixedDelayTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;

/** With default settings the sweeper is scheduled, at the configured interval, on its own scheduler. */
class SchedulingIT extends AbstractIntegrationTest {

    @Autowired
    ScheduledTaskHolder scheduledTasks;

    @Autowired
    @Qualifier("taskScheduler")
    TaskScheduler taskScheduler;

    @Autowired
    @Qualifier("messageBrokerTaskScheduler")
    TaskScheduler messageBrokerTaskScheduler;

    @Test
    void theExpiredHoldSweeperIsScheduled() {
        assertThat(scheduledTasks.getScheduledTasks())
                .map(scheduled -> scheduled.getTask())
                .filteredOn(task -> task.toString().contains(HoldSweepScheduler.class.getName() + ".sweep"))
                .singleElement()
                .isInstanceOfSatisfying(FixedDelayTask.class,
                        task -> assertThat(task.getIntervalDuration()).hasSeconds(10));
    }

    /** The sweeper has its own scheduler, not the WebSocket broker's heart-beat scheduler (SchedulingConfig). */
    @Test
    void scheduledJobsDoNotShareTheBrokersScheduler() {
        assertThat(taskScheduler).isNotSameAs(messageBrokerTaskScheduler)
                .isInstanceOfSatisfying(ThreadPoolTaskScheduler.class,
                        scheduler -> assertThat(scheduler.getThreadNamePrefix()).isEqualTo("scheduling-"));
    }
}
