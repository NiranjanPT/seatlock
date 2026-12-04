package com.seatlock.gateway.filter;

import com.seatlock.gateway.config.GatewayProperties;
import com.seatlock.gateway.error.GatewayProblemException;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/**
 * Refuses request bodies above {@code seatlock.gateway.max-request-size} (1 MB) with 413 ProblemDetail.
 *
 * <p>Why a limit at all: the API only takes small JSON bodies (posters are uploaded straight to S3/MinIO with a
 * presigned URL, never through the gateway), so a big body is a mistake or an attempt to tie up memory and bandwidth.
 *
 * <p>Same rule as SCG's {@code RequestSize} filter ({@code Content-Length} above the limit → refused before anything is
 * read or forwarded), with two differences: the refusal is a ProblemDetail like every other error (SCG's answer is an
 * empty 413), and chunked bodies, which have no {@code Content-Length}, are counted while they stream and cut off at
 * the limit.
 */
@Component
public class RequestSizeFilter implements GlobalFilter, Ordered {

    /**
     * First of SeatLock's global filters: refuse before verifying tokens or touching Redis. See {@link FilterOrders}.
     */
    public static final int ORDER = FilterOrders.REQUEST_SIZE;

    private final long maxBytes;

    public RequestSizeFilter(GatewayProperties properties) {
        this.maxBytes = properties.maxRequestSize().toBytes();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        long declared = request.getHeaders().getContentLength();
        if (declared > maxBytes) {
            return Mono.error(GatewayProblemException.payloadTooLarge(maxBytes));
        }
        if (declared >= 0) {
            return chain.filter(exchange); // the server reads at most Content-Length bytes
        }
        // No Content-Length (chunked or no body): count bytes as they arrive
        ServerHttpRequest counted = new ServerHttpRequestDecorator(request) {
            @Override
            public Flux<DataBuffer> getBody() {
                AtomicLong total = new AtomicLong();
                return super.getBody().map(buffer -> {
                    if (total.addAndGet(buffer.readableByteCount()) > maxBytes) {
                        DataBufferUtils.release(buffer);
                        throw GatewayProblemException.payloadTooLarge(maxBytes);
                    }
                    return buffer;
                });
            }
        };
        return chain.filter(exchange.mutate().request(counted).build());
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
