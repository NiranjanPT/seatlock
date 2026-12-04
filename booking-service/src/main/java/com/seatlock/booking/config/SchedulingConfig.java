package com.seatlock.booking.config;

import org.springframework.boot.task.ThreadPoolTaskSchedulerBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;

/**
 * Turns on {@code @Scheduled} methods (the expired-hold sweeper) and gives them their own scheduler.
 *
 * <p>Why explicit: the WebSocket broker defines a {@code TaskScheduler} bean of its own ({@code
 * messageBrokerTaskScheduler}, for STOMP heart-beats). With that bean present, Boot no longer creates its default
 * scheduler, and {@code @Scheduled} would quietly run on the broker's threads. A separate one keeps a slow sweep from
 * delaying heart-beats, and the thread names ({@code scheduling-1}) show in logs which job is which.
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig implements SchedulingConfigurer {

    private final ThreadPoolTaskScheduler taskScheduler;

    public SchedulingConfig(ThreadPoolTaskScheduler taskScheduler) {
        this.taskScheduler = taskScheduler;
    }

    /** Built with Boot's builder, so {@code spring.task.scheduling.*} properties still apply. */
    @Bean
    static ThreadPoolTaskScheduler taskScheduler(ThreadPoolTaskSchedulerBuilder builder) {
        return builder.threadNamePrefix("scheduling-").build();
    }

    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.setTaskScheduler(taskScheduler);
    }
}
