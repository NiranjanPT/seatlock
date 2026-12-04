package com.seatlock.booking.config;

import com.seatlock.booking.service.SeatEventBroadcaster;
import com.seatlock.booking.service.SeatEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Subscribes this replica to the Redis channel {@value SeatEventPublisher#CHANNEL}, so seat updates made on any replica
 * reach the WebSocket clients connected to this one (multi-replica fan-out).
 *
 * <p>Why Redis pub/sub and not a STOMP broker relay (RabbitMQ): Redis is already here for the seat locks, and live
 * updates are fire-and-forget hints (the seat map from the database is the truth), so pub/sub's "deliver to whoever
 * is listening right now, keep nothing" is exactly enough. No new service to run.
 *
 * <p>Listeners run on a {@link SyncTaskExecutor}, i.e. one after the other on the Redis client's thread, in the order
 * Redis delivered them. The container's default executor starts a thread per message, which can reorder two quick
 * updates for the same seat (RELEASED shown before HELD). The broadcaster does no I/O of its own (it only queues the
 * message for the STOMP clients), so it does not hold up that thread.
 */
@Configuration(proxyBeanMethods = false)
public class RedisSeatEventsConfig {

    @Bean
    RedisMessageListenerContainer seatEventsListenerContainer(RedisConnectionFactory connectionFactory,
            SeatEventBroadcaster broadcaster) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.setTaskExecutor(new SyncTaskExecutor());
        container.addMessageListener(broadcaster, new ChannelTopic(SeatEventPublisher.CHANNEL));
        return container;
    }
}
