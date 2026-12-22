package com.learning.discovery.gateway.loadbalancer;

import org.springframework.cloud.client.ServiceInstance;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Requests this gateway has sent to each downstream instance and not yet finished. Written by
 * {@link InFlightTrackingFilter}, read by {@link LeastInFlightLoadBalancer}. The counts are local to
 * one gateway process: a second gateway instance keeps its own.
 */
class InFlightRequestTracker {

    private final ConcurrentMap<String, AtomicInteger> inFlight = new ConcurrentHashMap<>();

    void started(ServiceInstance instance) {
        counter(instance).incrementAndGet();
    }

    void finished(ServiceInstance instance) {
        counter(instance).updateAndGet(current -> Math.max(0, current - 1));
    }

    int inFlight(ServiceInstance instance) {
        AtomicInteger counter = inFlight.get(key(instance));
        return counter == null ? 0 : counter.get();
    }

    private AtomicInteger counter(ServiceInstance instance) {
        return inFlight.computeIfAbsent(key(instance), key -> new AtomicInteger());
    }

    // Eureka always sets an instanceId; host:port covers discovery clients that do not.
    static String key(ServiceInstance instance) {
        String instanceId = instance.getInstanceId();
        return instanceId != null ? instanceId : instance.getHost() + ":" + instance.getPort();
    }
}
