package com.learning.discovery.gateway.loadbalancer;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.DefaultResponse;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import static com.learning.discovery.gateway.loadbalancer.TestInstances.instance;
import static org.assertj.core.api.Assertions.assertThat;

class InFlightTrackingFilterTest {

    private final InFlightRequestTracker tracker = new InFlightRequestTracker();
    private final InFlightTrackingFilter filter = new InFlightTrackingFilter(tracker);
    private final ServiceInstance instance = instance("a");
    private final Sinks.Empty<Void> downstream = Sinks.empty();
    private final GatewayFilterChain chain = exchange -> downstream.asMono();

    @Test
    void countsTheRequestWhileItIsInFlight() {
        filter.filter(exchangeRoutedTo(instance), chain).subscribe();
        assertThat(tracker.inFlight(instance)).isEqualTo(1);

        downstream.tryEmitEmpty();
        assertThat(tracker.inFlight(instance)).isZero();
    }

    @Test
    void releasesTheCountWhenTheDownstreamCallFails() {
        filter.filter(exchangeRoutedTo(instance), chain).subscribe(nothing -> { }, error -> { });

        downstream.tryEmitError(new IllegalStateException("connection refused"));

        assertThat(tracker.inFlight(instance)).isZero();
    }

    @Test
    void releasesTheCountWhenTheClientDisconnects() {
        Disposable request = filter.filter(exchangeRoutedTo(instance), chain).subscribe();
        assertThat(tracker.inFlight(instance)).isEqualTo(1);

        request.dispose();

        assertThat(tracker.inFlight(instance)).isZero();
    }

    @Test
    void ignoresRoutesWithoutALoadBalancedInstance() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/products"));

        filter.filter(exchange, ex -> Mono.empty()).block();

        assertThat(tracker.inFlight(instance)).isZero();
    }

    private MockServerWebExchange exchangeRoutedTo(ServiceInstance chosen) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/products"));
        exchange.getAttributes().put(ServerWebExchangeUtils.GATEWAY_LOADBALANCER_RESPONSE_ATTR,
                new DefaultResponse(chosen));
        return exchange;
    }
}
