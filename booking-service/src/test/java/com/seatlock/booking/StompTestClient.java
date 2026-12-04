package com.seatlock.booking;

import static org.awaitility.Awaitility.await;

import java.lang.reflect.Type;
import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * A real STOMP client for integration tests, like the browser's {@code @stomp/stompjs} would be: a native WebSocket
 * to {@code /ws}, then CONNECT with the access token, then SUBSCRIBE. Received seat updates are parsed into maps (not
 * into the server's DTO), so tests see exactly which JSON fields went over the wire.
 */
public final class StompTestClient implements AutoCloseable {

    /** How long a test waits for something that should happen. */
    public static final Duration TIMEOUT = Duration.ofSeconds(5);

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final WebSocketStompClient client;
    private final ThreadPoolTaskScheduler heartbeatScheduler = new ThreadPoolTaskScheduler();

    public StompTestClient() {
        heartbeatScheduler.setThreadNamePrefix("stomp-test-heartbeat-");
        heartbeatScheduler.initialize();
        client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setTaskScheduler(heartbeatScheduler);
        client.setDefaultHeartbeat(new long[] {10_000, 10_000});
        // The default SimpleMessageConverter hands payloads over as raw bytes; they are parsed here
    }

    /** Connects with {@code Authorization: Bearer <token>} in the CONNECT frame (or no header when token is null). */
    public CompletableFuture<StompSession> connectAsync(int port, String token, Recorder recorder) {
        return connectAsync(port, token, null, recorder);
    }

    public CompletableFuture<StompSession> connectAsync(int port, String token, String origin, Recorder recorder) {
        WebSocketHttpHeaders handshake = new WebSocketHttpHeaders();
        if (origin != null) {
            handshake.setOrigin(origin);
        }
        StompHeaders connect = new StompHeaders();
        if (token != null) {
            connect.add("Authorization", "Bearer " + token);
        }
        return client.connectAsync(URI.create("ws://localhost:" + port + "/ws"), handshake, connect, recorder);
    }

    /** Connects and waits for CONNECTED. */
    public Connection connect(int port, String token) {
        Recorder recorder = new Recorder();
        try {
            StompSession session = connectAsync(port, token, recorder)
                    .orTimeout(TIMEOUT.toSeconds(), TimeUnit.SECONDS).join();
            return new Connection(session, recorder);
        } catch (RuntimeException e) {
            throw new AssertionError("STOMP connect to port " + port + " failed; ERROR frames: "
                    + recorder.errorFrames + ", transport errors: " + recorder.transportErrors, e);
        }
    }

    @Override
    public void close() {
        client.stop();
        heartbeatScheduler.shutdown();
    }

    /** A connected session. */
    public record Connection(StompSession session, Recorder recorder) implements AutoCloseable {

        /**
         * Subscribes and returns the queue the updates arrive in. Waits until {@code subscriberCount} (the server
         * broker's subscriptions for this destination) has gone up, so the subscription is registered before the test
         * triggers anything. (Spring's simple broker sends no RECEIPT for SUBSCRIBE that could be awaited instead.)
         */
        public BlockingQueue<Map<String, Object>> subscribe(String destination, IntSupplier subscriberCount) {
            int before = subscriberCount.getAsInt();
            BlockingQueue<Map<String, Object>> updates = new LinkedBlockingQueue<>();
            session.subscribe(destination, new StompFrameHandler() {
                @Override
                public Type getPayloadType(StompHeaders headers) {
                    return byte[].class;
                }

                @Override
                public void handleFrame(StompHeaders headers, Object payload) {
                    updates.add(JSON.readValue((byte[]) payload, new TypeReference<Map<String, Object>>() { }));
                }
            });
            await().atMost(TIMEOUT).until(() -> subscriberCount.getAsInt() > before);
            return updates;
        }

        @Override
        public void close() {
            if (session.isConnected()) {
                session.disconnect();
            }
        }
    }

    /** Records what the server sent outside subscriptions: CONNECTED headers, ERROR frames, transport errors. */
    public static class Recorder extends StompSessionHandlerAdapter {

        public volatile StompHeaders connectedHeaders;
        public final BlockingQueue<StompHeaders> errorFrames = new LinkedBlockingQueue<>();
        public final BlockingQueue<Throwable> transportErrors = new LinkedBlockingQueue<>();

        @Override
        public void afterConnected(StompSession session, StompHeaders headers) {
            connectedHeaders = headers;
        }

        @Override
        public Type getPayloadType(StompHeaders headers) {
            return byte[].class;
        }

        /** Frames that belong to no subscription: here, only ERROR. */
        @Override
        public void handleFrame(StompHeaders headers, Object payload) {
            errorFrames.add(headers);
        }

        @Override
        public void handleException(StompSession session, StompCommand command, StompHeaders headers, byte[] payload,
                Throwable exception) {
            transportErrors.add(exception);
        }

        @Override
        public void handleTransportError(StompSession session, Throwable exception) {
            transportErrors.add(exception);
        }

        /** The {@code message} header of the next ERROR frame, waiting up to {@link #TIMEOUT}. */
        public String nextErrorMessage() throws InterruptedException {
            StompHeaders error = errorFrames.poll(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            return error == null ? null : error.getFirst("message");
        }
    }
}
