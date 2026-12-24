package com.learning.discovery.gateway.loadbalancer;

import org.springframework.cloud.client.ServiceInstance;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Requests this gateway has sent to each downstream instance and not yet finished. Written by
 * {@link InFlightTrackingFilter}, read by {@link LeastInFlightLoadBalancer}. The counts are local to
 * one gateway process: a second gateway instance keeps its own.
 */
class InFlightRequestTracker {

    private final ConcurrentMap<String, Integer> inFlight = new ConcurrentHashMap<>();

    void started(ServiceInstance instance) {
        inFlight.merge(key(instance), 1, Integer::sum);
    }

    // Removes the entry with its last request, so instances that have left the registry are not kept forever.
    void finished(ServiceInstance instance) {
        inFlight.computeIfPresent(key(instance), (key, count) -> count > 1 ? count - 1 : null);
    }

    int inFlight(ServiceInstance instance) {
        return inFlight.getOrDefault(key(instance), 0);
    }

    // Eureka always sets an instanceId; host:port covers discovery clients that do not.
    static String key(ServiceInstance instance) {
        String instanceId = instance.getInstanceId();
        return instanceId != null ? instanceId : instance.getHost() + ":" + instance.getPort();
    }
}
