package com.learning.discovery.gateway.loadbalancer;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.client.ServiceInstance;
import org.springframework.cloud.client.loadbalancer.DefaultRequest;

import static com.learning.discovery.gateway.loadbalancer.TestInstances.instance;
import static com.learning.discovery.gateway.loadbalancer.TestInstances.supplierOf;
import static org.assertj.core.api.Assertions.assertThat;

class LeastInFlightLoadBalancerTest {

    private final InFlightRequestTracker tracker = new InFlightRequestTracker();
    private final ServiceInstance a = instance("a");
    private final ServiceInstance b = instance("b");
    private final ServiceInstance c = instance("c");
    private final LeastInFlightLoadBalancer loadBalancer =
            new LeastInFlightLoadBalancer(supplierOf(a, b, c), TestInstances.SERVICE_ID, tracker);

    @Test
    void picksTheInstanceWithFewestRequestsInFlight() {
        tracker.started(a);
        tracker.started(a);
        tracker.started(b);

        assertThat(choose()).isEqualTo("c");
    }

    @Test
    void returnsToAnInstanceOnceItsRequestsFinish() {
        tracker.started(a);
        tracker.started(b);
        tracker.started(c);
        tracker.started(c);
        tracker.finished(a);

        assertThat(choose()).isEqualTo("a");
    }

    @Test
    void takesTiedInstancesInTurn() {
        tracker.started(c);

        assertThat(choose()).isEqualTo("a");
        assertThat(choose()).isEqualTo("b");
        assertThat(choose()).isEqualTo("a");
    }

    @Test
    void noInstancesGivesAnEmptyResponse() {
        LeastInFlightLoadBalancer empty =
                new LeastInFlightLoadBalancer(supplierOf(), TestInstances.SERVICE_ID, tracker);

        assertThat(empty.choose(new DefaultRequest<>()).block().hasServer()).isFalse();
    }

    @Test
    void finishedNeverDropsBelowZero() {
        tracker.finished(a);

        assertThat(tracker.inFlight(a)).isZero();
    }

    private String choose() {
        return loadBalancer.choose(new DefaultRequest<>()).block().getServer().getInstanceId();
    }
}
