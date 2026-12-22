package com.learning.discovery.gateway.loadbalancer;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.client.DefaultServiceInstance;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.loadbalancer.core.ServiceInstanceListSupplier;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

/** Fixed instance lists for the load balancer unit tests: no registry, no Spring context. */
final class TestInstances {

    static final String SERVICE_ID = "PRODUCT-SERVICE";

    private TestInstances() {
    }

    static ServiceInstance instance(String instanceId) {
        return new DefaultServiceInstance(instanceId, SERVICE_ID, "127.0.0.1", 8083, true);
    }

    static ServiceInstance instance(String instanceId, String weight) {
        return new DefaultServiceInstance(instanceId, SERVICE_ID, "127.0.0.1", 8083, true,
                Map.of(WeightedLoadBalancer.WEIGHT_METADATA_KEY, weight));
    }

    static ObjectProvider<ServiceInstanceListSupplier> supplierOf(ServiceInstance... instances) {
        ServiceInstanceListSupplier supplier = new ServiceInstanceListSupplier() {
            @Override
            public String getServiceId() {
                return SERVICE_ID;
            }

            @Override
            public Flux<List<ServiceInstance>> get() {
                return Flux.just(List.of(instances));
            }
        };
        return new ObjectProvider<>() {
            @Override
            public ServiceInstanceListSupplier getObject() {
                return supplier;
            }
        };
    }
}
