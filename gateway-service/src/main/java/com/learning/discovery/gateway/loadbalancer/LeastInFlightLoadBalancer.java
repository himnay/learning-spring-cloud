package com.learning.discovery.gateway.loadbalancer;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.DefaultResponse;
import org.springframework.cloud.client.loadbalancer.EmptyResponse;
import org.springframework.cloud.client.loadbalancer.Request;
import org.springframework.cloud.client.loadbalancer.Response;
import org.springframework.cloud.loadbalancer.core.NoopServiceInstanceListSupplier;
import org.springframework.cloud.loadbalancer.core.ReactorServiceInstanceLoadBalancer;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Custom strategy: picks the instance with the fewest requests in flight through this gateway, so a
 * slow instance, whose requests pile up, gets less new traffic. Instances tied on the lowest count
 * are taken in turn, which makes an idle pool behave like round robin.
 *
 * <p>The count rises only once {@link InFlightTrackingFilter} runs, a moment after the choice, so
 * requests arriving in the same instant can pick the same instance.
 */
class LeastInFlightLoadBalancer implements ReactorServiceInstanceLoadBalancer {

    private static final Logger log = LoggerFactory.getLogger(LeastInFlightLoadBalancer.class);

    private final ObjectProvider<ServiceInstanceListSupplier> supplierProvider;
    private final String serviceId;
    private final InFlightRequestTracker tracker;
    private final AtomicInteger tieBreaker = new AtomicInteger();

    LeastInFlightLoadBalancer(ObjectProvider<ServiceInstanceListSupplier> supplierProvider, String serviceId,
                              InFlightRequestTracker tracker) {
        this.supplierProvider = supplierProvider;
        this.serviceId = serviceId;
        this.tracker = tracker;
    }

    @Override
    public Mono<Response<ServiceInstance>> choose(Request request) {
        ServiceInstanceListSupplier supplier = supplierProvider.getIfAvailable(NoopServiceInstanceListSupplier::new);
        return supplier.get(request).next().map(this::pick);
    }

    private Response<ServiceInstance> pick(List<ServiceInstance> instances) {
        if (instances.isEmpty()) {
            log.warn("No instances available for service: {}", serviceId);
            return new EmptyResponse();
        }
        int lowest = Integer.MAX_VALUE;
        List<ServiceInstance> leastBusy = new ArrayList<>();
        for (ServiceInstance instance : instances) {
            int inFlight = tracker.inFlight(instance);
            if (inFlight < lowest) {
                lowest = inFlight;
                leastBusy.clear();
            }
            if (inFlight == lowest) {
                leastBusy.add(instance);
            }
        }
        ServiceInstance chosen = leastBusy.get(Math.floorMod(tieBreaker.getAndIncrement(), leastBusy.size()));
        log.debug("{}: least in flight -> {} ({} in flight)", serviceId, InFlightRequestTracker.key(chosen), lowest);
        return new DefaultResponse(chosen);
    }
}
