package com.learning.discovery.gateway.loadbalancer;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.loadbalancer.core.RandomLoadBalancer;
import org.springframework.cloud.loadbalancer.core.ReactorServiceInstanceLoadBalancer;
import org.springframework.cloud.loadbalancer.core.RoundRobinLoadBalancer;
import org.springframework.cloud.loadbalancer.support.LoadBalancerClientFactory;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/** Each lb:// service ID gets the load balancer named in app.loadbalancer.strategies. */
@ActiveProfiles("test")
@SpringBootTest(properties = "app.loadbalancer.strategies.inventory-service=weighted")
class LoadBalancerStrategyIT {

    @Autowired
    private LoadBalancerClientFactory clientFactory;

    @Test
    void userServiceUsesRoundRobin() {
        assertThat(loadBalancerFor("USER-SERVICE")).isInstanceOf(RoundRobinLoadBalancer.class);
    }

    @Test
    void orderServiceUsesRandom() {
        assertThat(loadBalancerFor("ORDER-SERVICE")).isInstanceOf(RandomLoadBalancer.class);
    }

    @Test
    void productServiceUsesLeastInFlight() {
        assertThat(loadBalancerFor("PRODUCT-SERVICE")).isInstanceOf(LeastInFlightLoadBalancer.class);
    }

    @Test
    void weightedCanBeSelectedByProperty() {
        assertThat(loadBalancerFor("INVENTORY-SERVICE")).isInstanceOf(WeightedLoadBalancer.class);
    }

    @Test
    void unlistedServiceFallsBackToRoundRobin() {
        assertThat(loadBalancerFor("SOME-OTHER-SERVICE")).isInstanceOf(RoundRobinLoadBalancer.class);
    }

    private ReactorServiceInstanceLoadBalancer loadBalancerFor(String serviceId) {
        return clientFactory.getInstance(serviceId, ReactorServiceInstanceLoadBalancer.class);
    }
}
