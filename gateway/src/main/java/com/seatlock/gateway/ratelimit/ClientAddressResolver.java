package com.seatlock.gateway.ratelimit;

import com.seatlock.gateway.config.GatewayProperties;
import java.net.InetSocketAddress;
import org.springframework.cloud.gateway.support.ipresolver.RemoteAddressResolver;
import org.springframework.cloud.gateway.support.ipresolver.XForwardedRemoteAddressResolver;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;

/**
 * Finds the client IP used as the rate-limit key for anonymous requests.
 *
 * <p>{@code X-Forwarded-For} is a list any client can pre-fill, so only the entries appended by our own proxies are
 * trustworthy. With {@code trusted-proxies = 0} (local, nothing in front) the TCP peer address is used and the header
 * is ignored. With 1 (behind the Kubernetes ingress) the last entry, written by the ingress, is used. Trusting the
 * whole header would let an attacker get a fresh bucket for every request by sending a random IP.
 */
@Component
public class ClientAddressResolver {

    private final RemoteAddressResolver delegate;

    public ClientAddressResolver(GatewayProperties properties) {
        this.delegate = properties.trustedProxies() > 0
                ? XForwardedRemoteAddressResolver.maxTrustedIndex(properties.trustedProxies())
                : new RemoteAddressResolver() { }; // default method: the TCP peer address
    }

    public String clientIp(ServerWebExchange exchange) {
        InetSocketAddress address = delegate.resolve(exchange);
        if (address == null) {
            return "unknown";
        }
        return address.getAddress() != null ? address.getAddress().getHostAddress() : address.getHostString();
    }
}
