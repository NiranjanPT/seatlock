package com.seatlock.booking.config;

import com.seatlock.common.events.BookingTopics;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;

/**
 * The topics booking-service publishes to. The broker has auto-create switched off (a typo must not silently create
 * a new topic), so they are declared here: on startup Spring's {@code KafkaAdmin} creates any that are missing and
 * leaves existing ones alone. notification-service declares the same topics (and their dead-letter topics), so either
 * service can start first.
 *
 * <p>{@value BookingTopics#PARTITIONS} partitions, keyed by booking id: one booking's events stay in order on one
 * partition, while different bookings are processed in parallel.
 */
@Configuration(proxyBeanMethods = false)
public class KafkaTopicsConfig {

    @Bean
    KafkaAdmin.NewTopics bookingTopics(OutboxProperties properties) {
        return new KafkaAdmin.NewTopics(BookingTopics.ALL.stream()
                .map(name -> topic(name, properties.topicReplicas()))
                .toArray(NewTopic[]::new));
    }

    static NewTopic topic(String name, short replicas) {
        return TopicBuilder.name(name).partitions(BookingTopics.PARTITIONS).replicas(replicas).build();
    }
}
