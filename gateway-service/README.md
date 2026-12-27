# <span style="color:hsl(201,80%,58%)">gateway-service</span>

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🧭 [Overview](#overview)
2. 🔀 [How a request reaches a service](#request-routing-flow)
3. ⚖️ [A load-balancing strategy per service](#lb-strategies)
4. 🚀 [Run it](#run-and-credentials)
5. 🔐 [Security](#security)
6. 📊 [Operations: what differs on the reactive stack](#actuator-endpoints)
7. 🔬 [Internals: Spring Cloud Gateway 5.0 (server-webflux)](#gateway-internals)
    - 7.1 [Package map](#gateway-internals-1)
    - 7.2 [From YAML to a route](#gateway-internals-2)
    - 7.3 [One request through the filter chain](#gateway-internals-3)
    - 7.4 [Global filters and their order](#gateway-internals-4)
    - 7.5 [Design patterns and principles in Spring Cloud Gateway](#gateway-internals-5)
8. 🧪 [Tests](#tests)
9. ⚠️ [Gotchas](#gotchas)
10. ❓ [Q&A](#qa)
    - 10.1 🔥 [The `gateway` actuator endpoint is `access: unrestricted` and `env` POST + `refresh` are on — what can someone holding the credentials do to the route table, and why is that worse than on a backend?](#qa-actuator-route-injection)
    - 10.2 🔥 [Why are the service specs routed at `/api-docs/{service}` instead of `/v3/api-docs/{service}` — and what decides who wins when a gateway route and a local handler match the same path?](#qa-route-vs-handler-precedence)
    - 10.3 🔥 [A teammate adds a `GlobalFilter` that checks an API key with a blocking JDBC lookup — what happens under load, and how do you catch and fix it?](#qa-blocking-in-filter)
    - 10.4 🔥🔥 [Traffic grows 10× across 3 gateway instances — design per-client rate limiting, timeouts and circuit breaking at this edge, given that every client here logs in as the same `admin` user](#qa-edge-rate-limit-breaker)
    - 10.5 🔥🔥 [Canary `user-service` v2 at 5 % of traffic through this gateway — how, given Eureka discovery and `order-service` calling `user-service` directly?](#qa-canary-release)
    - 10.6 🔥 [What are the drawbacks of Spring Cloud LoadBalancer, which picks the instance for every `lb://` route here?](#qa-loadbalancer-drawbacks)
    - 10.7 [Does Spring Cloud LoadBalancer need Redis?](#qa-loadbalancer-redis)
    - 10.8 [Which load-balancing strategies does Spring Cloud LoadBalancer offer, and how would you switch the gateway to one?](#qa-loadbalancer-strategies)

The one address clients need. `gateway-service` listens on port 8080, looks at the path, and passes the request to a
service that has the right name in the registry. The [root README](../README.md) shows its place among the other
services; this page explains what happens inside it.

<a id="overview"></a>

## <span style="color:hsl(288,80%,58%)">1. 🧭 <a name="h-01-overview"><img src="images/icons/heading/README/01-overview.svg" height="36" align="middle" alt="Overview"></a></span>

A gateway is a list of **routes**. Each route has a predicate (does this request match?), a target, and optionally
filters that change the request on its way. These are the routes in
[application.yml](src/main/resources/application.yml):

<img src="images/tables/README/overview.webp" width="700" alt="Table: Overview (/api/users/**, /api/orders/**, /api/products/**, /api-docs/{service})">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Overview -->
| Requests for           | go to                               | Filter                                                                                                   |
|------------------------|-------------------------------------|----------------------------------------------------------------------------------------------------------|
| `/api/users/**`        | `lb://USER-SERVICE`                 | none, the path stays the same                                                                            |
| `/api/orders/**`       | `lb://ORDER-SERVICE`                | none                                                                                                     |
| `/api/products/**`     | `lb://PRODUCT-SERVICE`              | none                                                                                                     |
| `/api-docs/{service}`  | the service with that name          | `SetPath=/v3/api-docs`: the service's own API description ([Q2](#qa-route-vs-handler-precedence))         |

</details>

`lb://` stands for "load-balanced". What follows it is a name in the Eureka registry, so there is no host or port in
the whole file. `GET /actuator/gateway/routes` prints the routes of the running gateway.

The last row feeds one Swagger UI for all three services, at http://localhost:8080/swagger-ui.html. The descriptions
use a relative server URL, so *Try it out* calls the gateway like any other client.

The gateway runs on the **reactive** stack: Spring WebFlux on Netty, instead of Spring MVC on Tomcat. A few threads
handle all connections and never wait for an answer, which suits a program that mostly waits for others. It also means
that the security, test and actuator classes are the reactive ones.

<details><summary>Dependencies (as of 2026)</summary>

<img src="images/tables/README/for-dependency-in-pom-xml-version.webp" width="700" alt="Table: For, Dependency in pom.xml, Version (gateway, registry and load balancer, combined Swagger UI, login, actuator, Quartz, tracing, tests)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| For                | Dependency in [pom.xml](pom.xml)                                                              | Version                          |
|--------------------|-----------------------------------------------------------------------------------------------|----------------------------------|
| gateway            | `spring-cloud-starter-gateway-server-webflux`                                                 | Spring Cloud 2025.1.4 (5.0.4)    |
| registry and load balancer | `spring-cloud-starter-netflix-eureka-client`                                          | Spring Cloud 2025.1.4            |
| combined Swagger UI | `springdoc-openapi-starter-webflux-ui`                                                       | springdoc 3.2.0                  |
| login, actuator, Quartz, tracing | the `security`, `actuator`, `quartz` and `opentelemetry` starters               | Spring Boot 4.1.2                |
| tests              | `spring-boot-starter-test`, `spring-boot-webtestclient`, `spring-boot-starter-security-test`  | Spring Boot 4.1.2                |

</details>

</details>

<a id="request-routing-flow"></a>

## <span style="color:hsl(201,80%,58%)">2. 🔀 <a name="h-02-how-a-request-reaches-a-service"><img src="images/icons/heading/README/02-how-a-request-reaches-a-service.svg" height="36" align="middle" alt="How a request reaches a service"></a></span>

Three libraries share the work, and it helps to keep them apart:

- **Spring Cloud Gateway** matches the route and forwards the request.
- **Spring Cloud LoadBalancer** picks one instance.
- **The Eureka client** only knows which instances exist.

Here is `GET /api/users/1` on its way through them (class names from Gateway 5.0.4 and LoadBalancer 5.0.4, as of 2026):

```text
client ─► gateway-service :8080
  1. RoutePredicateHandlerMapping       Path=/api/users/** matches route user-service (lb://USER-SERVICE)
  2. RouteToRequestUrlFilter            target URL = lb://USER-SERVICE/api/users/1
  3. ReactiveLoadBalancerClientFilter   sees lb:// and asks Spring Cloud LoadBalancer
       RoundRobinLoadBalancer.choose()
         └─ CachingServiceInstanceListSupplier             remembers the list for 35 s
              └─ DiscoveryClientServiceInstanceListSupplier
                   └─ Eureka client: its local copy of the registry   ◄── no network call
       picks 127.0.0.1:8081, registered as secure → https://127.0.0.1:8081/api/users/1
  4. NettyRoutingFilter                 sends the request to that instance
```

<a id="request-routing-eureka-client-jobs"></a>

### What the Eureka client does, and when it uses the network

<img src="images/tables/README/what-the-eureka-client-does-and-when-it-uses-the-n.webp" width="700" alt="Table: What the Eureka client does, and when it uses the network (register GATEWAY-SERVICE, heartbeat, fetch the registry, first all of it, then the changes, answer &quot;which instances does USER-SERVICE have?&quot;)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: What the Eureka client does, and when it uses the network -->
| Job                                                         | When                                    | Calls `eureka-server`? |
|-------------------------------------------------------------|-----------------------------------------|------------------------|
| register `GATEWAY-SERVICE`                                  | at startup                              | yes                    |
| heartbeat                                                   | every 10 s                              | yes                    |
| fetch the registry, first all of it, then the changes       | at startup, then every 30 s             | yes                    |
| **answer "which instances does `USER-SERVICE` have?"**      | for requests, at most every 35 s        | **no, local copy**     |

</details>

The answer contains only instances with status `UP`. Two things follow from that. Marking an instance `OUT_OF_SERVICE`
takes it out of rotation, which a [rolling deployment](../README.md#faq-zero-error-rolling-deploy) can use. And an
instance that has crashed stays in the answer until the registry has removed it
([how long that takes](../README.md#faq-worst-case-detection)).

If `eureka-server` is down, routing goes on with the last copy. And because Gateway and LoadBalancer only know the
interface `ReactiveDiscoveryClient`, Eureka could be replaced by Consul, Kubernetes or a fixed list without touching a
route.

<a id="lb-strategies"></a>

## <span style="color:hsl(341,80%,58%)">3. ⚖️ <a name="h-03-a-load-balancing-strategy-per-service"><img src="images/icons/heading/README/03-a-load-balancing-strategy-per-service.svg" height="36" align="middle" alt="A load-balancing strategy per service"></a></span>

When a service has several instances, step 3 above has to choose. Spring Cloud uses round robin everywhere unless you
say otherwise. This gateway lets you say it per service:

```yaml
app:
  loadbalancer:
    strategies:
      user-service: round-robin
      order-service: random
      product-service: least-in-flight   # or: weighted
```

<img src="images/tables/README/a-load-balancing-strategy-per-service.webp" width="700" alt="Table: A load-balancing strategy per service (round-robin, random, least-in-flight, weighted)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: A load-balancing strategy per service -->
| Value             | How it picks                                                                                    | Good when                                                                 |
|-------------------|-------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------|
| `round-robin`     | the instances in turn; also used for a service that isn't listed                                | instances and requests are all about the same size                        |
| `random`          | any instance                                                                                    | the same, with many gateways: they can't fall into step with each other   |
| `least-in-flight` | the one with the fewest requests this gateway is still waiting for; ties are taken in turn      | some requests or instances are slow, because a slow one collects requests and is then avoided |
| `weighted`        | by the `weight` each instance publishes; weights 3 and 1 give A A B A                           | instances have different sizes, or a new version should get a small share |

</details>

The first two come with Spring Cloud. The other two are written here:
[`LeastInFlightLoadBalancer`](src/main/java/com/learning/discovery/gateway/loadbalancer/LeastInFlightLoadBalancer.java)
and [`WeightedLoadBalancer`](src/main/java/com/learning/discovery/gateway/loadbalancer/WeightedLoadBalancer.java).

### How the choice is wired

Spring Cloud LoadBalancer creates a small application context **for each service name**, at its first request, and takes
the load balancer from there. So a bean that is built in that context can depend on the name:

1. [`LoadBalancerStrategyConfig`](src/main/java/com/learning/discovery/gateway/loadbalancer/LoadBalancerStrategyConfig.java)
   tells Spring Cloud to load one extra class into each of these contexts.
2. That class,
   [`StrategyLoadBalancerClientConfig`](src/main/java/com/learning/discovery/gateway/loadbalancer/StrategyLoadBalancerClientConfig.java),
   reads the service name, looks up the strategy and returns the matching load balancer. The default round-robin bean
   steps aside.

It has no `@Configuration` on purpose. Component scanning would otherwise also put its bean into the main context.

### Counting requests in flight

`least-in-flight` needs to know how many requests are open per instance. The gateway filter
[`InFlightTrackingFilter`](src/main/java/com/learning/discovery/gateway/loadbalancer/InFlightTrackingFilter.java) runs
right after the instance is chosen. It counts up when the request leaves and down when it ends, whether with an answer,
an error or a client that gave up. Spring Cloud has a hook for this, `LoadBalancerLifecycle`, but the gateway doesn't
call it when a client disconnects, and such a request would stay counted forever.

Each gateway instance counts only its own requests.

### Try it

```bash
# a second product-service; both now belong to PRODUCT-SERVICE
INSTANCE_WEIGHT=3 mvn -pl product-service spring-boot:run -Dspring-boot.run.arguments=--server.port=8093

# the gateway with the weighted strategy, logging every pick
mvn -pl gateway-service spring-boot:run -Dspring-boot.run.arguments="\
--app.loadbalancer.strategies.product-service=weighted \
--logging.level.com.learning.discovery.gateway.loadbalancer=debug"
```

Call `http://localhost:8080/api/products` a few times. The gateway's log names the strategy at the first call, then the
chosen instance for each request: three of four go to port 8093. Only the two custom strategies log their picks. For
the others, compare the request counts of the instances, as shown in the
[root README](../README.md#load-balancing).

`INSTANCE_WEIGHT` ends up in the instance's Eureka metadata. A missing or invalid weight counts as 1.

<a id="run-and-credentials"></a>

## <span style="color:hsl(66,80%,50%)">4. 🚀 <a name="h-04-run-it"><img src="images/icons/heading/README/04-run-it.svg" height="36" align="middle" alt="Run it"></a></span>

Start the registry and the backends first ([root README](../README.md#run-order)), then:

```bash
cd learning-spring-cloud
mvn -pl gateway-service spring-boot:run

curl -u admin:admin http://localhost:8080/api/users
curl -u admin:admin http://localhost:8080/api/orders/101/with-user
curl -u admin:admin http://localhost:8080/actuator/gateway/routes
curl http://localhost:8080/actuator/health      # public
curl -i http://localhost:8080/api/users         # 401, no login
```

<a id="security"></a>

## <span style="color:hsl(256,80%,58%)">5. 🔐 <a name="h-05-security"><img src="images/icons/heading/README/05-security.svg" height="36" align="middle" alt="Security"></a></span>

Two different things are checked: the user's password on the way in, and the gateway's certificate on the way out.

**On the way in: HTTP Basic.** Every path needs the login, except the ones under `app.security.public-paths`: health,
info, Swagger UI and the API descriptions. CSRF protection is off, because there is no browser session to protect, and
it would block the buttons of Spring Boot Admin.

**The password travels on.** The gateway passes the `Authorization` header to the service, which checks it again.
Nothing special is needed for that, since the gateway forwards all headers except those that belong to one connection
only, such as `Keep-Alive`. Many gateways remove the header with `RemoveRequestHeader=Authorization`. Here that would
turn every call into a `401` from the service. In production you would check a token at the gateway and relay that
instead ([root FAQ 12.10](../README.md#faq-shared-credentials-blast-radius)).

**On the way out: the gateway's certificate.** The services speak HTTPS and want to know which service is calling. One
property gives the gateway's HTTP client the key and the trusted CA:

```yaml
spring.cloud.gateway.server.webflux.httpclient.ssl.ssl-bundle: ${app.tls.client-bundle}
```

The gateway itself listens on plain HTTP, so it never sees a client certificate and has no filter for them. The
[root README](../README.md#https) explains the certificates.

### Making logins visible

The reactive `HttpBasic` support doesn't publish an event when someone logs in, so the audit log in Spring Boot Admin
would stay empty. [SecurityConfig](src/main/java/com/learning/discovery/gateway/config/SecurityConfig.java) wraps the
authentication manager and publishes the events itself:

```java
var publisher = new DefaultAuthenticationEventPublisher(eventPublisher);
return authentication -> delegate.authenticate(authentication)
        .doOnNext(publisher::publishAuthenticationSuccess)
        .doOnError(AuthenticationException.class,
                ex -> publisher.publishAuthenticationFailure(ex, authentication));
```

Spring Boot turns these events into entries under `/actuator/auditevents`.

<a id="actuator-endpoints"></a>

## <span style="color:hsl(33,80%,58%)">6. 📊 <a name="h-06-operations-what-differs-on-the-reactive-stack"><img src="images/icons/heading/README/06-operations-what-differs-on-the-reactive-stack.svg" height="36" align="middle" alt="Operations: what differs on the reactive stack"></a></span>

The gateway exposes the same endpoints as every other module, listed in the
[root README](../README.md#actuator-endpoints), with two differences:

- **`gateway` is extra.** It shows routes and filters, and feeds the *Gateway* page in Spring Boot Admin. It can also
  add routes while the gateway is running, which [Q1](#qa-actuator-route-injection) looks at from an attacker's side.
- **`jolokia` is missing.** It needs the servlet stack, so there is no *JMX* page for this module.

```bash
curl -u admin:admin http://localhost:8080/actuator/gateway/globalfilters
curl -u admin:admin "http://localhost:8080/actuator/auditevents?type=AUTHENTICATION_SUCCESS"
```

A Quartz job logs a heartbeat every minute, so that the *Quartz* page has something to show. The log goes to
`logs/gateway-service.log` in the repo root.

<a id="gateway-internals"></a>

## <span style="color:hsl(270,70%,62%)">7. 🔬 <a name="h-07-internals-spring-cloud-gateway-5-0-server-webflux"><img src="images/icons/heading/README/07-internals-spring-cloud-gateway-5-0-server-webflux.svg" height="36" align="middle" alt="Internals: Spring Cloud Gateway 5.0 (server-webflux)"></a></span>

You don't need this section to use the gateway. It helps when you write a filter or debug one. Everything here was read
from the source of `spring-cloud-gateway-server-webflux` 5.0.4 (Spring Cloud 2025.1.4, as of 2026).

The gateway is an ordinary WebFlux application with one unusual "controller": a ***handler mapping that matches
routes***, and a ***handler that runs a sorted chain of filters***. The last filter in the chain sends the request on.

<a id="gateway-internals-1"></a>

### 7.1 Package map

<img src="images/tables/README/package-map.webp" width="708" alt="Table: Package map (route, config, handler, handler.predicate, filter, filter.factory, filter.headers, discovery, actuate, support)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Package map -->
| Package (`org.springframework.cloud.gateway`) | Key types | Job |
|---|---|---|
| `route` | `Route` (id, uri, order, `AsyncPredicate`, filters, metadata), `RouteDefinition`, `RouteLocator`, `RouteDefinitionRouteLocator`, `CachingRouteLocator`, `CompositeRouteDefinitionLocator`, `CachingRouteDefinitionLocator` | where routes come from and how definitions become runtime routes |
| `config` | `GatewayAutoConfiguration`, `PropertiesRouteDefinitionLocator` (reads `spring.cloud.gateway.server.webflux.routes`), `HttpClientFactory`, `HttpClientProperties`, `HttpClientSslConfigurer` | wiring, the shared Netty `HttpClient`, TLS (the `ssl-bundle` used here) |
| `handler` | `RoutePredicateHandlerMapping`, `FilteringWebHandler`, `AsyncPredicate` | match a route, run its filter chain |
| `handler.predicate` | `PathRoutePredicateFactory`, `HostRoutePredicateFactory`, `MethodRoutePredicateFactory`, `HeaderRoutePredicateFactory`, `WeightRoutePredicateFactory`, … | `Path=/api/users/**` and friends |
| `filter` | `GlobalFilter`, `GatewayFilter`, `GatewayFilterChain`, `OrderedGatewayFilter`; `RouteToRequestUrlFilter`, `ReactiveLoadBalancerClientFilter`, `NettyRoutingFilter`, `NettyWriteResponseFilter`, `WebsocketRoutingFilter`, `ForwardRoutingFilter`, `GatewayMetricsFilter` | the pipeline |
| `filter.factory` | `SetPathGatewayFilterFactory` (used here for the api-docs routes), `RewritePath…`, `AddRequestHeader…`, `RequestRateLimiter…`, `CircuitBreaker…`, `Retry…` | per-route filters, configured by name in YAML |
| `filter.headers` | `HttpHeadersFilter` (`XForwardedHeadersFilter`, `ForwardedHeadersFilter`, `RemoveHopByHopHeadersFilter`) | which headers go downstream and back |
| `discovery` | `DiscoveryClientRouteDefinitionLocator` | optional "one route per registered service" (not enabled here) |
| `actuate` | `GatewayControllerEndpoint` (`/actuator/gateway/routes`, `/refresh`, …) | inspect and change routes at runtime |
| `support` | `ServerWebExchangeUtils` (exchange attribute keys), `DelegatingServiceInstance` | the shared state between filters |

</details>

<a id="gateway-internals-2"></a>

### 7.2 From YAML to a route

A route exists in two forms: as data, the way the YAML file describes it (`RouteDefinition`), and as an object that can
match and filter requests (`Route`). A *locator* finds the definitions, a second one builds the routes from them, and a
cache around it keeps the result:

<img src="images/diagrams/readme-01-from-yaml-to-a-route.jpg" width="1000" alt="From YAML to a route">

- ***Names become factories*** — `Path=…` in YAML is a call to `PathRoutePredicateFactory`, and `SetPath=…` one to
  `SetPathGatewayFilterFactory`. `RouteDefinitionRouteLocator` finds them by that name prefix and combines all
  predicates of a route with "and".
- ***`CachingRouteLocator`*** caches the resulting `Flux<Route>` and rebuilds it on `RefreshRoutesEvent` (fired by
  `POST /actuator/gateway/refresh`, by `/actuator/refresh` when route properties change, or by your code), so route
  changes need no restart.

<a id="gateway-internals-3"></a>

### 7.3 One request through the filter chain

<img src="images/diagrams/readme-02-one-request-through-the-filter-chain.jpg" width="1000" alt="One request through the filter chain">

The numbers are the filters' positions in the chain ([7.4](#gateway-internals-4)). `NettyWriteResponseFilter` stands
near the front and still acts last, because it waits for the rest of the chain:

- ***"Pre" and "post" are just Reactor operators*** — code before `chain.filter(exchange)` runs on the way in, code in
  `.then(...)` after it runs on the way out. `NettyWriteResponseFilter` has order `-1`, so it is near the outermost
  layer and writes the downstream response after everything else finished.
- ***Exchange attributes are the bus*** — filters don't call each other; they read and write well-known keys in
  `ServerWebExchangeUtils` (`GATEWAY_ROUTE_ATTR`, `GATEWAY_REQUEST_URL_ATTR`, `GATEWAY_ORIGINAL_REQUEST_URL_ATTR`,
  `CLIENT_RESPONSE_ATTR`, …).
- ***Order decides who wins*** — route filters (e.g. `SetPath`) get their position in the route definition, globals
  their `getOrder()`; both lists are merged and sorted on every request.

<a id="gateway-internals-4"></a>

### 7.4 Global filters and their order

<img src="images/tables/README/global-filters-and-their-order.webp" width="860" alt="Table: Global filters and their order (HIGHEST_PRECEDENCE, HIGHEST_PRECEDENCE + 1000, -1, 0, 0, 10000, 10150, 10151, 10151, LOWEST_PRECEDENCE − 1, LOWEST_PRECEDENCE)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Global filters and their order -->
| Order | Global filter | Role |
|---|---|---|
| `HIGHEST_PRECEDENCE` | `RemoveCachedBodyFilter` | releases a body cached by an earlier filter |
| `HIGHEST_PRECEDENCE + 1000` | `AdaptCachedBodyGlobalFilter` | re-exposes a cached request body (retries, `ReadBody` predicate) |
| `-1` | `NettyWriteResponseFilter` | writes the proxied response back (post phase) |
| `0` | `ForwardPathFilter` | path handling for `forward:` routes |
| `0` | `GatewayMetricsFilter` | `spring.cloud.gateway.requests` timer |
| `10000` | `RouteToRequestUrlFilter` | combines route URI and request path into the target URL |
| `10150` | `ReactiveLoadBalancerClientFilter` | resolves `lb://SERVICE` to one instance, picks `https` for secure instances |
| `10151` | `LoadBalancerServiceInstanceCookieFilter` | sticky-session cookie (when enabled) |
| `10151` | `InFlightTrackingFilter` (this module) | counts open requests per instance, see [section 3](#lb-strategies) |
| `LOWEST_PRECEDENCE − 1` | `WebsocketRoutingFilter` | `ws://` / `wss://` proxying |
| `LOWEST_PRECEDENCE` | `NettyRoutingFilter`, `ForwardRoutingFilter` | the actual HTTP call / in-process forward |

</details>

A custom `GlobalFilter` ordered below `10150` sees `lb://…`; above it, the resolved instance URL.

<a id="gateway-internals-5"></a>

### 7.5 Design patterns and principles in Spring Cloud Gateway

<img src="images/tables/README/design-patterns-and-principles-in-spring-cloud-gat.webp" width="743" alt="Table: Design patterns and principles in Spring Cloud Gateway (Chain of Responsibility (pipeline), Adapter, Factory (named, config-driven), Composite predicates (Specification), Strategy, Composite, Decorator / …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Design patterns and principles in Spring Cloud Gateway -->
| Pattern / principle | Where | What it buys |
|---|---|---|
| ***Chain of Responsibility (pipeline)*** | `GatewayFilterChain` / `DefaultGatewayFilterChain` with sorted `GatewayFilter`s | every cross-cutting concern (auth headers, rewrite, LB, retry, proxy) is one link |
| ***Adapter*** | `FilteringWebHandler.GatewayFilterAdapter` wraps each `GlobalFilter` as a `GatewayFilter` (+ `OrderedGatewayFilter`) | one chain type for global and per-route filters |
| ***Factory (named, config-driven)*** | `RoutePredicateFactory` / `GatewayFilterFactory` beans resolved by name prefix (`Path`, `SetPath`) with typed `Config` objects | YAML shortcuts like `SetPath=/v3/api-docs` without code |
| ***Composite predicates (Specification)*** | `AsyncPredicate.and/or/negate` combining a route's predicates | arbitrary match rules from simple parts |
| ***Strategy*** | `RouteDefinitionLocator`s (properties, discovery, Redis, custom), load-balancer algorithms (`RoundRobinLoadBalancer`, random, …), `HttpHeadersFilter`s | change where routes come from or how instances are chosen without touching the pipeline |
| ***Composite*** | `CompositeRouteDefinitionLocator` merges every locator | properties and discovery routes side by side |
| ***Decorator / cache-aside*** | `CachingRouteLocator`, `CachingRouteDefinitionLocator` around the real locators | route building happens once, not per request |
| ***Observer (events)*** | `RefreshRoutesEvent`, `RefreshRoutesResultEvent`, `ApplicationListener` | hot route reload |
| ***Context object*** | exchange attributes (`ServerWebExchangeUtils`) | loose coupling between filters |
| ***Reverse proxy / gateway*** | `NettyRoutingFilter` + `HttpHeadersFilter`s | single entry point, header hygiene, TLS termination point for the backends |
| ***Non-blocking I/O, event loop*** | WebFlux + Reactor Netty end to end | thousands of concurrent proxied requests on a few threads — which is also why one blocking call in a filter stalls everything ([Q3](#qa-blocking-in-filter)) |

</details>

<a id="tests"></a>

## <span style="color:hsl(0,80%,58%)">8. 🧪 <a name="h-08-tests"><img src="images/icons/heading/README/08-tests.svg" height="36" align="middle" alt="Tests"></a></span>

```bash
mvn -pl gateway-service verify
```

[GatewayServiceApplicationIT](src/test/java/com/learning/discovery/gateway/GatewayServiceApplicationIT.java) starts the
whole gateway on a random port, with the Eureka client switched off:

<img src="images/tables/README/tests.webp" width="860" alt="Table: Tests (healthEndpointReportsUpWithoutCredentials, protectedPathWithoutCredentialsIsUnauthorized, protectedPathWithCredentialsIsAllowedAndAudited, quartzHeartbeatJobIsRegistered, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Tests -->
| Test                                              | Checks                                                                                                                                                                   |
|---------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `healthEndpointReportsUpWithoutCredentials`       | `GET /actuator/health` with no auth → 200, `$.status == "UP"` (permitAll works)                                                                                          |
| `protectedPathWithoutCredentialsIsUnauthorized`   | `GET /actuator/env` with no auth → 401                                                                                                                                   |
| `protectedPathWithCredentialsIsAllowedAndAudited` | `GET /actuator/env` as `admin:admin` → 200; then `/actuator/auditevents?type=AUTHENTICATION_SUCCESS` returns `$.events[0].principal == "admin"` (auditing wrapper works) |
| `quartzHeartbeatJobIsRegistered`                  | `GET /actuator/quartz/jobs/demo/heartbeatJob` → 200, `$.name == "heartbeatJob"`                                                                                          |
| `aggregatedSwaggerUiListsTheServiceSpecs`         | `/swagger-ui.html` → 3xx; `/v3/api-docs/swagger-config` lists 3 `urls`, `order-service` → `/api-docs/order-service`                                                       |

</details>

The load-balancing strategies of [section 3](#lb-strategies) have tests of their own:

<img src="images/tables/README/the-load-balancing-strategies-of-section-3-have-te.webp" width="700" alt="Table: The load-balancing strategies of section 3 have tests of their own (LoadBalancerStrategyIT, LeastInFlightLoadBalancerTest, WeightedLoadBalancerTest, InFlightTrackingFilterTest)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: The load-balancing strategies of section 3 have tests of their own -->
| Test class | Checks |
|---|---|
| `LoadBalancerStrategyIT` | each service ID gets the balancer named in `app.loadbalancer.strategies`; unlisted → round robin |
| `LeastInFlightLoadBalancerTest` | fewest in flight wins, ties in turn, empty list → empty response |
| `WeightedLoadBalancerTest` | 3:1 weights give A A B A; equal weights act as round robin; bad weights count as 1 |
| `InFlightTrackingFilterTest` | count goes up while a request is open and back down on success, error and client disconnect |

</details>

**Not covered:** a real request through an `lb://` route, because that needs a registered backend. The commands in
[section 4](#run-and-credentials) check it by hand.

<a id="gotchas"></a>

## <span style="color:hsl(306,80%,58%)">9. ⚠️ <a name="h-09-gotchas"><img src="images/icons/heading/README/09-gotchas.svg" height="36" align="middle" alt="Gotchas"></a></span>

<img src="images/tables/README/gotchas.webp" width="860" alt="Table: Gotchas (503 Service Unavailable on /api/**, 500 Internal Server Error, Connection refused in the log, 401, although the password is right for the gateway, the gateway doesn't appear in the registry, 401 in …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Gotchas -->
| You see                                              | Why                                                                                                     | What to do                                                                       |
|------------------------------------------------------|---------------------------------------------------------------------------------------------------------|----------------------------------------------------------------------------------|
| `503 Service Unavailable` on `/api/**`               | no instance has that name: the service isn't started, or not in the gateway's copy yet                  | check https://localhost:8761, wait up to a minute, try again                     |
| `500 Internal Server Error`, `Connection refused` in the log | the chosen instance is gone but still in the gateway's copy                                     | wait; [root FAQ 12.9](../README.md#faq-worst-case-detection) says how long       |
| `401`, although the password is right for the gateway | the service has other credentials than the gateway                                                    | set `ACTUATOR_USER` and `ACTUATOR_PASSWORD` the same for every module            |
| the gateway doesn't appear in the registry, `401` in its log | the same, between the gateway and `eureka-server`                                               | the same                                                                         |
| a renamed service is no longer found                 | `spring.application.name` is the name in the registry, and the route still has the old one              | change the route too                                                             |
| routes copied from an older example do nothing       | the prefix is now `spring.cloud.gateway.server.webflux.routes`; it was `spring.cloud.gateway.routes` before 2025 (as of 2026) | use the new prefix                                          |

</details>

**Servlet libraries don't belong here.** `spring-boot-starter-web`, `HttpSecurity` and Jolokia are for the servlet
stack, and adding the starter would conflict with the gateway's own server. The module also has no Lombok, unlike the
three services, so classes here create their logger with `LoggerFactory`.

<a id="qa"></a>

## <span style="color:hsl(116,80%,58%)">10. ❓ <a name="h-10-q-a"><img src="images/icons/heading/README/10-q-a.svg" height="36" align="middle" alt="Q&amp;A"></a></span>

<a id="qa-actuator-route-injection"></a>

**Q1. 🔥 The `gateway` actuator endpoint is `access: unrestricted` and `env` POST + `refresh` are on. What can someone
holding the credentials do to the route table, and why is that worse than on a backend?**

- ***They can rewrite where traffic goes.*** `POST /actuator/gateway/routes/{id}` with a route definition, then
  `POST /actuator/gateway/refresh`, adds a live route to ***any*** URI — no restart, no config change in Git.
  `POST /actuator/env` + `POST /actuator/refresh` does the same via properties.
- ***Why the gateway is the worst place for this***:
  - ***Credential exfiltration*** — routes forward the caller's `Authorization` header unchanged ([section 5](#security)).
    A route `Path=/api/users/**` → `https://attacker.example` (ordered before the real one) harvests every user's
    Basic credentials while still proxying the response, so nobody notices.
  - ***SSRF*** — a route to `http://169.254.169.254/` or an internal admin port turns the gateway into a proxy into
    the private network, with the gateway's own network position.
  - ***History*** — CVE-2022-22947 was remote code execution through exactly this endpoint (SpEL in route
    definitions added via the actuator), fixed in Spring Cloud Gateway 3.1.1 / 3.0.7. Patched versions still let an
    authorised caller redirect traffic — that's a feature, not a bug.
- ***Hardening*** (beyond the shared-credential problem in the root [FAQ 12.10](../README.md#faq-shared-credentials-blast-radius)):

<img src="images/tables/README/hardening-beyond-the-shared-credential-problem-in.webp" width="700" alt="Table: Hardening (beyond the shared-credential problem in the root FAQ 12.10) (Restrict writes, Remove runtime config edit, Separate management plane, Routes as code, Egress allowlist)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Hardening (beyond the shared-credential problem in the root FAQ 12.10) -->
| Control                    | How                                                                                                    |
|----------------------------|--------------------------------------------------------------------------------------------------------|
| Restrict writes            | `POST`/`DELETE` on `/actuator/gateway/**` need a separate admin role (method-based security matcher), or don't expose `gateway` in prod |
| Remove runtime config edit | `env.post.enabled: false`; no `refresh`/`restart` exposure outside dev                                 |
| Separate management plane  | `management.server.port` bound to an internal interface; not reachable through the public listener     |
| Routes as code             | routes only from versioned config; diff `GET /actuator/gateway/routes` against Git in a periodic check |
| Egress allowlist           | network policy so the gateway can only reach backend subnets — limits SSRF even if a route is injected |

</details>

- ***Detect*** — audit events for every actuator POST (the `auditing` manager already records who authenticated),
  alerts on route count changes, and egress to unexpected hosts.

<a id="qa-route-vs-handler-precedence"></a>

**Q2. 🔥 Why are the service specs routed at `/api-docs/{service}` instead of `/v3/api-docs/{service}` — and what
decides who wins when a gateway route and a local handler match the same path?**

- ***Local handlers win.*** The gateway's `RoutePredicateHandlerMapping` runs at order `1`
  (`spring.cloud.gateway.server.webflux.handler-mapping.order`, default 1, as of 2026), after WebFlux's annotated
  controller mapping (order 0). springdoc serves `/v3/api-docs/{group}` from a controller, so a gateway route on that
  path is never reached — springdoc would answer with an (empty or unknown) group named `user-service`. Moving the
  routes to `/api-docs/**` sidesteps the collision; `SetPath=/v3/api-docs` rewrites them for the backends.
- ***Among routes***, the first matching route wins, ordered by each route's `order` (default 0) and then
  declaration order. Overlaps bite when someone later adds `/api/users/admin/**` below `/api/users/**`: it never
  matches unless given a lower `order`.
- ***Security sees the path before routing*** — `SecurityWebFilterChain` runs as a `WebFilter` ahead of any handler
  mapping, so `public-paths` must list the ***external*** path (`/api-docs/**`), not the rewritten one. Every new
  public route is a security decision: `/api-docs/**` here exposes the downstream specs without credentials (they are
  public on the services too).
- ***How to check*** — `GET /actuator/mappings` lists local handlers with their order; `GET /actuator/gateway/routes`
  lists routes in match order. A collision shows up as a path present in both.
- ***Review rule*** — never route a path prefix that a local starter owns (`/actuator/**`, `/v3/api-docs/**`,
  `/swagger-ui/**`, `/webjars/**`); add an integration test per route that asserts the response came from the
  backend (e.g. a backend-only header or body field).

<a id="qa-blocking-in-filter"></a>

**Q3. 🔥 A teammate adds a `GlobalFilter` that checks an API key with a blocking JDBC lookup. What happens under load,
and how do you catch and fix it?**

- ***The whole gateway stalls, not just that route.*** Reactor Netty runs every request on a small set of event-loop
  threads (about one per CPU core). A 20 ms blocking query on an event loop means that loop serves nothing else for
  20 ms — at 8 cores the gateway tops out near 8 / 0.02 = ***400 req/s for every route***, health checks included.
- ***Symptoms*** — latency climbs on all routes at once while CPU stays low; thread dumps show
  `reactor-http-nio-*` threads in socket reads or JDBC calls; liveness probes time out and the instance gets
  restarted.
- ***Same trap elsewhere in this module*** — the `auditing` authentication manager is non-blocking only because
  `ReactiveUserDetailsService` is in-memory here. Swap it for a JDBC-backed user store and every Basic login blocks an
  event loop.
- ***Catch it***:
  - BlockHound in tests — fails a test when a blocking call happens on a non-blocking thread.
  - Code review rule: no `JdbcTemplate`, `RestTemplate`, `RestClient`, `.block()` or `Thread.sleep` in gateway
    filters.
  - Metrics: Reactor Netty event-loop pending tasks, and p99 across all routes moving together.
- ***Fix, best first***:
  1. A reactive client (R2DBC, `WebClient`, reactive Redis) for the lookup.
  2. Cache the key → principal mapping (Caffeine `AsyncCache`) so the lookup is rare.
  3. Last resort: wrap the call in `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())` — moves the
     block off the event loop, but bounded elastic has a cap (10 × cores by default) and queues behind it.
- ***Trade-off*** — `boundedElastic` is a pressure valve, not a design: under real load it just moves the queue.

<a id="qa-edge-rate-limit-breaker"></a>

**Q4. 🔥🔥 Traffic grows 10× and you run 3 gateway instances. Design per-client rate limiting, timeouts and circuit
breaking at this edge — given that every client here logs in as the same `admin` user.**

***Distributed token-bucket limiting keyed by a real client identity, a per-route timeout budget, and a circuit
breaker with a fast fallback — and first fix identity, because a key resolver on the principal puts every client in
one bucket here.***

- ***Rate limiting***
  - Spring Cloud Gateway's `RequestRateLimiter` filter with `RedisRateLimiter` (token bucket in Redis, needs the
    reactive Redis starter): `replenishRate`, `burstCapacity`, `requestedTokens`; responds `429` with
    `X-RateLimit-*` headers.
  - ***Key choice*** — the default `PrincipalNameKeyResolver` keys on the authenticated name: with one shared
    `admin` user, one noisy client exhausts the budget for everyone. Use a per-client identity (API key, OAuth2
    `client_id`, JWT `sub`) — not `X-Forwarded-For`, which clients can spoof.
  - ***Local vs distributed*** — a per-instance in-memory limiter allows 3× the intended rate across 3 instances and
    shifts as the LB rebalances; Redis gives one global bucket at the cost of a network hop per request and a new
    dependency. Decide what happens when Redis is down (fail open for availability, fail closed for abuse-sensitive
    routes).
- ***Timeouts*** — set `spring.cloud.gateway.server.webflux.httpclient.connect-timeout` / `response-timeout`
  globally (unset today), override per route with route metadata (`response-timeout`, `connect-timeout`) — e.g.
  orders with a downstream call to `user-service` get more than plain lookups. Edge timeout > downstream timeout (see
  root [FAQ 12.11](../README.md#faq-slow-downstream-cascade)).
- ***Circuit breaker*** — `CircuitBreaker` filter (Spring Cloud CircuitBreaker + Resilience4j) per route with a
  `fallbackUri: forward:/fallback/users` returning a fast `503` + `Retry-After`, so a dying backend costs microseconds
  instead of a timeout each.
- ***Retry*** — `Retry` filter only for `GET`, only on connect errors/`502`/`503`, at most 1 retry with backoff,
  ***inside*** the breaker so failed retries count towards opening it.

```yaml
- id: user-service
  uri: lb://USER-SERVICE
  predicates:
    - Path=/api/users/**
  metadata:
    response-timeout: 2000
  filters:
    - name: RequestRateLimiter
      args:
        redis-rate-limiter.replenishRate: 50
        redis-rate-limiter.burstCapacity: 100
        key-resolver: "#{@clientIdKeyResolver}"
    - name: CircuitBreaker
      args:
        fallbackUri: forward:/fallback/users
    - name: Retry
      args:
        retries: 1            # methods defaults to GET
        statuses: BAD_GATEWAY,SERVICE_UNAVAILABLE
```

- ***Capacity check*** — Netty handles 10× connections cheaply; the real limits are downstream (Tomcat threads in
  the backends) and Redis round-trips. Load-test with [../load-tests](../load-tests/README.md) and watch where p99
  breaks first.
- ***Monitor*** — `429` rate per client, breaker state transitions, gateway `5xx`/`504` per route, Redis latency.
- ***Trade-off to state*** — the limiter protects backends from clients; the breaker protects the gateway and
  clients from backends. You need both, and neither replaces capacity planning.

<a id="qa-canary-release"></a>

**Q5. 🔥🔥 Canary `user-service` v2 at 5 % of traffic through this gateway. How, given Eureka discovery and
`order-service` calling `user-service` directly?**

***Do the split where all callers meet — the load-balancer layer, using instance metadata — not only in gateway
routes; a gateway-only canary leaks, because `order-service` reaches `user-service` without the gateway.***

- ***Option A: gateway `Weight` predicate*** — register v2 under a separate service ID (`USER-SERVICE-V2`), two
  routes in one weight group (`Weight=users, 95` / `Weight=users, 5`). Simple and visible in
  `/actuator/gateway/routes`, but `order-service`'s `UserClient` (`https://USER-SERVICE`) never sees v2, so the
  canary only covers external traffic.
- ***Option B: metadata-aware load balancing*** — keep one service ID; v2 instances register with
  `eureka.instance.metadata-map.version: v2`. A custom `ServiceInstanceListSupplier` (or `ReactorLoadBalancer`) in
  ***both*** the gateway and `order-service` picks v2 for a hash-selected 5 % of users. All callers see the same split.
- ***Option C: header-based routing for testers first*** — route `X-Canary: true` to v2 (gateway predicate +
  propagate the header to `UserClient`), then switch to percentage.

<img src="images/tables/README/q-a.webp" width="700" alt="Table: Q&amp;A (Covers service calls, Stickiness, Change the split, Effort)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Q&A -->
| Concern              | A. Weight predicate         | B. Metadata-aware LB                       |
|----------------------|-----------------------------|--------------------------------------------|
| Covers service calls | no — gateway traffic only   | yes — every `@LoadBalanced` caller         |
| Stickiness           | random per request          | hash on user ID → same user, same version  |
| Change the split     | edit routes + `refresh`     | config property read by the supplier       |
| Effort               | config only                 | code in each calling module                |

</details>

- ***Stickiness matters*** — random per-request splits make one user flip between v1 and v2 within a page; hash on a
  stable key (user ID, `client_id`) so a user's experience and error reports are consistent.
- ***Compatibility*** — v1 and v2 serve simultaneously: response shape changes must be additive (old
  `UserSummary` readers in `order-service` must tolerate new fields); DB migrations expand-then-contract.
- ***Rollback*** — split to 0 % (or deregister v2 instances: `OUT_OF_SERVICE`, see root
  [FAQ 12.13](../README.md#faq-zero-error-rolling-deploy)); cache layers mean rollback takes up to a couple of
  minutes to fully apply.
- ***Decide with data*** — tag spans and metrics with the instance version (a `version` resource attribute or tag),
  compare v1 vs v2 error rate and p99 in Zipkin and metrics; automate promote/rollback on thresholds.

<a id="qa-loadbalancer-drawbacks"></a>

**Q6. 🔥 What are the drawbacks of Spring Cloud LoadBalancer, which picks the instance for every `lb://` route here?**

- ***Where it comes from here*** — `gateway-service/pom.xml` doesn't declare it: `spring-cloud-starter-loadbalancer`
  arrives transitively (5.0.4 as of 2026). For each `lb://` request the gateway's `ReactiveLoadBalancerClientFilter`
  asks the balancer [configured for that service](#lb-strategies) for an instance from Eureka's cached list
  (root [FAQ: load balancing](../README.md#faq-load-balancing), [why LoadBalancer](../README.md#faq-why-loadbalancer)).
  This module sets no `spring.cloud.loadbalancer.*` property, so caching, health checks and retries run on their
  defaults.
- ***Drawbacks***

<img src="images/tables/README/drawback-what-it-means-in-this-module.webp" width="860" alt="Table: #, Drawback, What it means in this module (1, 2, 3, 4, 5, 6, 7, 8, 9)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| # | Drawback | What it means in this module |
|---|---|---|
| 1 | ***Blind algorithms*** — only round robin and random are built in | An instance stuck on slow Postgres queries still gets every Nth request. That's why this module brings its own `least-in-flight` for `PRODUCT-SERVICE`; the other two services still have the drawback |
| 2 | ***Stale instance list*** — three caches stack up | Eureka eviction (~60–90 s after a crash, [eureka Q2](../eureka-server/README.md#qa-crash-eviction-timeline)) + this gateway's registry fetch (default 30 s, not overridden here) + the balancer's own cache (`spring.cloud.loadbalancer.cache.ttl`, default 35 s) → a dead instance can keep getting traffic for a minute or more ([root FAQ: worst case](../README.md#faq-worst-case-detection)) |
| 3 | ***No outlier ejection*** | An instance that is `UP` in Eureka but returns 500s keeps its full share. Envoy-style meshes eject it automatically; here you need a circuit breaker plus retry ([Q4](#qa-edge-rate-limit-breaker)) |
| 4 | ***No retry by default*** | No `Retry` filter on these routes, so a request that lands on a dead instance fails to the client. `spring.cloud.loadbalancer.retry.*` applies to `@LoadBalanced` clients; the gateway's own `Retry` route filter is the gateway equivalent (idempotent methods only) |
| 5 | ***Default cache in production*** | Caffeine isn't on this module's classpath, so the balancer uses its simple built-in cache and logs a startup warning recommending Caffeine. Adding `com.github.ben-manes.caffeine:caffeine` switches it (`spring-context-support`, the other requirement, already comes in through Quartz) |
| 6 | ***No global view*** | Each of the 3 gateway instances ([Q4](#qa-edge-rate-limit-breaker)) keeps its own round-robin counter; they don't coordinate, and with few instances the spread can be uneven for short periods |
| 7 | ***Health checks multiply*** | The optional `health-check` filter makes ***every*** gateway instance probe ***every*** backend instance (`interval` default 25 s): callers × instances requests to `/actuator/health` |
| 8 | ***Java-only library*** | Every caller configures it separately (`order-service` has its own `@LoadBalanced` client, [root FAQ](../README.md#faq-order-calls-user)); a non-Java client can't use it. A mesh or server-side LB does it once for everyone |
| 9 | ***Long-lived connections*** | HTTP/2 or WebSocket connections are balanced once, at connect time — later requests on that connection don't rebalance |

</details>

- ***When it's still the right choice*** — no extra network hop or proxy to run, and it works anywhere Eureka works.
  On Kubernetes the cluster's `Service` already balances, so this layer usually adds little ([root FAQ: Kubernetes](../README.md#faq-migrate-to-kubernetes)).

<a id="qa-loadbalancer-redis"></a>

**Q7. Does Spring Cloud LoadBalancer need Redis?**

- ***No.*** It runs ***in memory inside each caller*** (here, inside every `gateway-service` instance):
  - the instance list comes from the local Eureka registry copy and is cached in the JVM (`cache.ttl` 35 s);
  - the round-robin position, sticky choices and retry state also live in the caller;
  - nothing is shared between callers, so there's nothing to put in Redis.
- ***Where Redis does appear in Spring Cloud*** — the gateway's `RequestRateLimiter` filter with `RedisRateLimiter`,
  which needs a shared counter across gateway instances ([Q4](#qa-edge-rate-limit-breaker)), and Spring Session.
  Neither is load balancing, and this module uses neither (no Redis dependency in `pom.xml`).
- ***Sticky sessions don't need Redis either*** — `request-based-sticky-session` keeps the chosen instance in a cookie
  (`sc-lb-instance-id` by default) that the client sends back.

<a id="qa-loadbalancer-strategies"></a>

**Q8. Which load-balancing strategies does Spring Cloud LoadBalancer offer, and how would you switch the gateway to one?**

- ***Two layers*** — an ***algorithm*** picks one instance; ***instance-list filters*** first narrow down which
  instances the algorithm can pick from. Names below checked against `spring-cloud-loadbalancer` 5.0.4 (as of 2026).

<img src="images/tables/README/layer-strategy-what-it-does-how-to-enable.webp" width="934" alt="Table: Layer, Strategy, What it does, How to enable (Algorithm, Algorithm, Algorithm, Filter, Filter, Filter, Filter, Filter, Filter, Filter, Filter, Filter)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Layer | Strategy | What it does | How to enable |
|---|---|---|---|
| Algorithm | `RoundRobinLoadBalancer` ***(default, used here for `USER-SERVICE`)*** | Cycles through instances, one counter per gateway instance | nothing |
| Algorithm | `RandomLoadBalancer` ***(used here for `ORDER-SERVICE`)*** | Random pick | `ReactorLoadBalancer` bean in a `@LoadBalancerClient` config |
| Algorithm | Custom ***(used here for `PRODUCT-SERVICE`: least in flight; weighted also available)*** | Your own `ReactorServiceInstanceLoadBalancer.choose()` — least-connections, latency-aware, hash on a user ID | same as above |
| Filter | `default` ***(used here)*** | Discovery client + cache | `spring.cloud.loadbalancer.configurations=default` |
| Filter | `zone-preference` | Prefer instances in the caller's zone (`spring.cloud.loadbalancer.zone`) | `configurations=zone-preference` |
| Filter | `health-check` | Caller probes each instance and drops failing ones (`health-check.interval` 25 s) | `configurations=health-check` |
| Filter | `same-instance-preference` | Stick to the previously chosen instance while it's available | `configurations=same-instance-preference` |
| Filter | `request-based-sticky-session` | Route by the `sc-lb-instance-id` cookie | `configurations=request-based-sticky-session` + `sticky-session.add-service-instance-cookie=true` |
| Filter | `weighted` | Share of traffic by a weight in instance metadata | `configurations=weighted` |
| Filter | `subset` | Each caller uses only a deterministic subset of instances (`subset.size`, default 100) — fewer connections in big fleets | `configurations=subset` |
| Filter | `api-version` | Pick instances that serve the requested API version (Spring Framework 7 API versioning) | `configurations=api-version` |
| Filter | Hint-based | Route by a hint header (`X-SC-LB-Hint`) matched to a `hint` in instance metadata | custom supplier built with `ServiceInstanceListSupplier.builder()...withHints()` |

</details>

- ***Switch the whole gateway*** — one property in `application.yml`:

```yaml
spring:
  cloud:
    loadbalancer:
      configurations: health-check   # or zone-preference, weighted, subset, ...
```

- ***Switch one service only*** — this gateway does it with one property per service, see
  [section 3](#lb-strategies). The plain Spring Cloud way is a
  `@LoadBalancerClient(name = "USER-SERVICE", configuration = UserLbConfig.class)`
  whose config class is ***not*** component-scanned (otherwise it applies to every service); each service ID gets its own
  child context on first use. Full mechanics and a custom-algorithm example:
  [learning-architecture-design-pattern-microservice.md §9](https://github.com/himnay/learning/blob/main/learning-architecture-design-pattern-microservice.md#18-how-does-client-side-load-balancing-work-spring-cloud-loadbalancer).
- ***Pick by problem*** — dead instances lingering → `health-check` + `Retry` filter; multi-zone → `zone-preference`;
  mixed instance sizes or canary → `weighted` ([Q5](#qa-canary-release)); hundreds of instances → `subset`;
  slow-instance avoidance → custom algorithm or a service mesh.
