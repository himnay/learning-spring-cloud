package com.learning.discovery.gateway.loadbalancer;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.DefaultRequest;
import org.springframework.cloud.client.loadbalancer.Response;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static com.learning.discovery.gateway.loadbalancer.TestInstances.instance;
import static com.learning.discovery.gateway.loadbalancer.TestInstances.supplierOf;
import static org.assertj.core.api.Assertions.assertThat;

class WeightedLoadBalancerTest {

    @Test
    void sharesRequestsInProportionToWeightAndSpreadsThemOut() {
        WeightedLoadBalancer loadBalancer = new WeightedLoadBalancer(
                supplierOf(instance("a", "3"), instance("b", "1")), TestInstances.SERVICE_ID);

        List<String> picks = pick(loadBalancer, 8);

        assertThat(picks).containsExactly("a", "a", "b", "a", "a", "a", "b", "a");
        assertThat(Collections.frequency(picks, "a")).isEqualTo(6);
    }

    @Test
    void equalWeightsBehaveLikeRoundRobin() {
        WeightedLoadBalancer loadBalancer = new WeightedLoadBalancer(
                supplierOf(instance("a"), instance("b"), instance("c")), TestInstances.SERVICE_ID);

        assertThat(pick(loadBalancer, 6)).containsExactly("a", "b", "c", "a", "b", "c");
    }

    @Test
    void missingOrInvalidWeightCountsAsOne() {
        assertThat(WeightedLoadBalancer.weightOf(instance("a"))).isEqualTo(1);
        assertThat(WeightedLoadBalancer.weightOf(instance("a", "heavy"))).isEqualTo(1);
        assertThat(WeightedLoadBalancer.weightOf(instance("a", "0"))).isEqualTo(1);
        assertThat(WeightedLoadBalancer.weightOf(instance("a", "-2"))).isEqualTo(1);
        assertThat(WeightedLoadBalancer.weightOf(instance("a", " 5 "))).isEqualTo(5);
    }

    @Test
    void noInstancesGivesAnEmptyResponse() {
        WeightedLoadBalancer loadBalancer = new WeightedLoadBalancer(supplierOf(), TestInstances.SERVICE_ID);

        Response<ServiceInstance> response = loadBalancer.choose(new DefaultRequest<>()).block();

        assertThat(response.hasServer()).isFalse();
    }

    private static List<String> pick(WeightedLoadBalancer loadBalancer, int times) {
        List<String> picks = new ArrayList<>();
        for (int i = 0; i < times; i++) {
            picks.add(loadBalancer.choose(new DefaultRequest<>()).block().getServer().getInstanceId());
        }
        return picks;
    }
}
