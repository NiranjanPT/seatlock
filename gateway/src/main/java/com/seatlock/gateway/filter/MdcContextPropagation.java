package com.seatlock.gateway.filter;

import com.seatlock.common.web.CorrelationIds;
import io.micrometer.context.ContextRegistry;
import org.slf4j.MDC;
import org.springframework.context.annotation.Configuration;

/**
 * Makes the correlation id in the Reactor {@code Context} visible to logging, which reads the SLF4J MDC (a ThreadLocal).
 *
 * <p>Why this is needed: in a servlet service one thread handles one request, so a ThreadLocal MDC "just works". In
 * WebFlux a request hops between a few Netty event-loop threads, and each thread serves many requests, so a value put
 * into the MDC at the start would leak into other requests' log lines or be missing later. The reactive way is to keep
 * the id in the Reactor Context (attached to the subscription, not to a thread). With
 * {@code spring.reactor.context-propagation=auto}, Reactor uses this registered accessor to copy the Context value into
 * the MDC around each operator and to clear it afterwards.
 */
@Configuration(proxyBeanMethods = false)
public class MdcContextPropagation {

    static {
        // Registering the same key again (another test context in the same JVM) replaces the previous accessor
        ContextRegistry.getInstance().registerThreadLocalAccessor(
                CorrelationIds.MDC_KEY,
                () -> MDC.get(CorrelationIds.MDC_KEY),
                value -> MDC.put(CorrelationIds.MDC_KEY, value),
                () -> MDC.remove(CorrelationIds.MDC_KEY));
    }
}
