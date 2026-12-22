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

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Custom strategy: smooth weighted round robin (the algorithm nginx uses). Each instance advertises
 * a weight in its Eureka metadata ({@code eureka.instance.metadata-map.weight}); an instance with
 * weight 3 gets three requests for every one sent to an instance with weight 1, spread out rather
 * than in a burst (A A B A, not A A A B).
 *
 * <p>Per pick: add each instance's weight to its running score, choose the highest score, then
 * subtract the total weight from the chosen one.
 */
class WeightedLoadBalancer implements ReactorServiceInstanceLoadBalancer {

    static final String WEIGHT_METADATA_KEY = "weight";
    static final int DEFAULT_WEIGHT = 1;

    private static final Logger log = LoggerFactory.getLogger(WeightedLoadBalancer.class);

    private final ObjectProvider<ServiceInstanceListSupplier> supplierProvider;
    private final String serviceId;
    private final Map<String, Integer> scores = new HashMap<>();   // guarded by "this"

    WeightedLoadBalancer(ObjectProvider<ServiceInstanceListSupplier> supplierProvider, String serviceId) {
        this.supplierProvider = supplierProvider;
        this.serviceId = serviceId;
    }

    @Override
    public Mono<Response<ServiceInstance>> choose(Request request) {
        ServiceInstanceListSupplier supplier = supplierProvider.getIfAvailable(NoopServiceInstanceListSupplier::new);
        return supplier.get(request).next().map(this::pick);
    }

    private synchronized Response<ServiceInstance> pick(List<ServiceInstance> instances) {
        if (instances.isEmpty()) {
            log.warn("No instances available for service: {}", serviceId);
            return new EmptyResponse();
        }
        Set<String> live = instances.stream().map(InFlightRequestTracker::key).collect(Collectors.toSet());
        scores.keySet().retainAll(live);   // forget instances that left the registry

        int totalWeight = 0;
        ServiceInstance chosen = null;
        int highestScore = Integer.MIN_VALUE;
        for (ServiceInstance instance : instances) {
            int weight = weightOf(instance);
            totalWeight += weight;
            int score = scores.merge(InFlightRequestTracker.key(instance), weight, Integer::sum);
            if (score > highestScore) {
                highestScore = score;
                chosen = instance;
            }
        }
        scores.merge(InFlightRequestTracker.key(chosen), -totalWeight, Integer::sum);
        log.debug("{}: weighted -> {} (weight {})", serviceId, InFlightRequestTracker.key(chosen), weightOf(chosen));
        return new DefaultResponse(chosen);
    }

    // Missing, non-numeric or non-positive weights count as 1, so a typo cannot take an instance out of rotation.
    static int weightOf(ServiceInstance instance) {
        Map<String, String> metadata = instance.getMetadata();
        String value = metadata == null ? null : metadata.get(WEIGHT_METADATA_KEY);
        if (value == null) {
            return DEFAULT_WEIGHT;
        }
        try {
            int weight = Integer.parseInt(value.trim());
            return weight > 0 ? weight : DEFAULT_WEIGHT;
        } catch (NumberFormatException e) {
            return DEFAULT_WEIGHT;
        }
    }
}
