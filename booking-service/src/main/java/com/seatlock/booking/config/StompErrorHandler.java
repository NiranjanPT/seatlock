package com.seatlock.booking.config;

import java.nio.charset.StandardCharsets;
import org.springframework.messaging.Message;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.web.socket.messaging.StompSubProtocolErrorHandler;

/**
 * Turns a refused frame into a clean STOMP ERROR frame, e.g. {@code message:Unauthorized}. Spring's default would put
 * the wrapping {@code MessageDeliveryException}'s text into it, which names internal channels. Other errors keep the
 * default handling. After sending an ERROR frame Spring closes the WebSocket, as the STOMP spec requires.
 */
class StompErrorHandler extends StompSubProtocolErrorHandler {

    @Override
    public Message<byte[]> handleClientMessageProcessingError(Message<byte[]> clientMessage, Throwable ex) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof StompAccessDeniedException denied) {
                StompHeaderAccessor accessor = StompHeaderAccessor.create(StompCommand.ERROR);
                accessor.setMessage(denied.getMessage());
                accessor.setLeaveMutable(true);
                return MessageBuilder.createMessage(denied.getMessage().getBytes(StandardCharsets.UTF_8),
                        accessor.getMessageHeaders());
            }
        }
        return super.handleClientMessageProcessingError(clientMessage, ex);
    }
}
