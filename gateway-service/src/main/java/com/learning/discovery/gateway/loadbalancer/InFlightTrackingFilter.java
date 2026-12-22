package com.learning.discovery.gateway.loadbalancer;

import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.Response;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.ReactiveLoadBalancerClientFilter;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Counts the requests in flight per downstream instance, for {@link LeastInFlightLoadBalancer}.
 *
 * <p>Runs right after {@link ReactiveLoadBalancerClientFilter}, which has by then stored the chosen
 * instance in the exchange. The count goes down in {@code doFinally}, which also fires when the
 * client disconnects mid-request. A {@code LoadBalancerLifecycle} bean would be the usual hook, but
 * the gateway calls its {@code onComplete} only on success or error, not on cancellation, so a
 * cancelled request would stay counted forever.
 */
class InFlightTrackingFilter implements GlobalFilter, Ordered {

    private final InFlightRequestTracker tracker;

    InFlightTrackingFilter(InFlightRequestTracker tracker) {
        this.tracker = tracker;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Response<ServiceInstance> response =
                exchange.getAttribute(ServerWebExchangeUtils.GATEWAY_LOADBALANCER_RESPONSE_ATTR);
        if (response == null || !response.hasServer()) {
            return chain.filter(exchange);   // route without lb://, nothing was chosen
        }
        ServiceInstance instance = response.getServer();
        return Mono.defer(() -> {
            tracker.started(instance);
            return chain.filter(exchange).doFinally(signal -> tracker.finished(instance));
        });
    }

    @Override
    public int getOrder() {
        return ReactiveLoadBalancerClientFilter.LOAD_BALANCER_CLIENT_FILTER_ORDER + 1;
    }
}
