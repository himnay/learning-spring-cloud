# <span style="color:hsl(24,80%,58%)">order-service</span>

<a id="table-of-contents"></a>

## <span style="color:hsl(201,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🧭 [Overview and REST API](#overview)
2. 🚀 [Run it](#run)
3. 🗄️ [Persistence: Spring Data JDBC + Flyway](#persistence)
4. ⚡ [The cache, and the job that keeps it warm](#caching)
5. 📞 [Calling user-service](#calling-user-service)
6. 🔐 [Security and sessions](#security)
7. 📊 [Health checks, metrics and jobs](#actuator)
8. 🧪 [Tests](#tests)
9. 🛠️ [Gotchas and troubleshooting](#gotchas)
10. ❓ [Q&A](#qa)
    - 10.1 [What are the different ways Spring Boot Admin can call `order-service`, and what does `order-service` need for each?](#qa-sba-call-options)
    - 10.2 🔥 [The `orders` table grows from 6 rows to 5 million — what does `OrderCacheRefresher` do to the heap, Postgres and the hit rate with `maximumSize=1000`?](#qa-refresher-at-scale)
    - 10.3 🔥 [Postgres is down for two minutes — what do readiness, Eureka, the gateway and callers see, and should `db` be in the readiness group?](#qa-postgres-outage-readiness)
    - 10.4 🔥 [What does Spring Session JDBC cost at 3 instances and 10× browser users, and what risk hides in `csrf.ignoringRequestMatchers("/api/**")` once sessions exist?](#qa-jdbc-session-cost)
    - 10.5 🔥🔥 [Add `POST /api/orders` that checks the user exists — design it for client retries, 3 instances with local caches and a flaky `user-service`](#qa-create-order-design)
    - 10.6 🔥🔥 [Turn `HeartbeatJob` into a nightly billing job that must run exactly once across 3 instances, survive a node crash mid-run and never double-bill](#qa-exactly-once-job)

Serves orders from its own Postgres, on port 8082. It is the busiest of the three services: besides a database it has a
cache, a scheduled job, browser sessions, and it is the only one that calls another service. This page covers those.
What all services share (registry, passwords, certificates, build) is in the [root README](../README.md).

<a id="overview"></a>

## <span style="color:hsl(330,80%,58%)">1. 🧭 <a name="h-01-overview-and-rest-api"><img src="images/icons/heading/README/01-overview-and-rest-api.svg" height="36" align="middle" alt="Overview and REST API"></a></span>

<img src="images/tables/README/overview-and-rest-api.webp" width="700" alt="Table: Overview and REST API (GET /api/orders, GET /api/orders/{id}, GET /api/orders/{id}/with-user)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Overview and REST API -->
| Request                          | Returns                                                | Read from                                                        |
|----------------------------------|--------------------------------------------------------|------------------------------------------------------------------|
| `GET /api/orders`                | all orders                                             | always Postgres                                                  |
| `GET /api/orders/{id}`           | one order, or `404`                                    | the [cache](#caching), then Postgres                             |
| `GET /api/orders/{id}/with-user` | the order and the user who placed it                   | the same, plus a [call to `user-service`](#calling-user-service) |

</details>

All three need the login. Errors come back as `application/problem+json`, the standard format for HTTP errors, from
[`ApiExceptionHandler`](src/main/java/com/learning/discovery/order/controller/ApiExceptionHandler.java). The API can be
tried in [Swagger UI](https://localhost:8082/swagger-ui.html).

The data types are three records:

```java
@Table("orders")
public record Order(@Id Long id, Long userId, String product, int quantity) {}

public record UserSummary(Long id, String name, String email) {}      // what user-service returns
public record OrderWithUser(Order order, UserSummary user) {}         // the answer of /with-user
```

<details><summary>Dependencies (as of 2026)</summary>

<img src="images/tables/README/for-dependency-in-pom-xml.webp" width="700" alt="Table: For, Dependency in pom.xml (web, registry, database, local database, cache, login and sessions, operations, tests)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| For                 | Dependency in [pom.xml](pom.xml)                                                                                    |
|---------------------|----------------------------------------------------------------------------------------------------------------------|
| web                 | `spring-boot-starter-webmvc`, `springdoc-openapi-starter-webmvc-ui`                                                  |
| registry            | `spring-cloud-starter-netflix-eureka-client`, `spring-cloud-starter-loadbalancer`                                    |
| database            | `spring-boot-starter-data-jdbc`, `spring-boot-starter-flyway`, `flyway-database-postgresql`, `postgresql`            |
| local database      | `spring-boot-docker-compose` (optional)                                                                              |
| cache               | `spring-boot-starter-cache`, `caffeine`                                                                              |
| login and sessions  | `spring-boot-starter-security`, `spring-boot-starter-session-jdbc`                                                   |
| operations          | `spring-boot-starter-actuator`, `spring-boot-starter-quartz`, `spring-boot-starter-opentelemetry`, `jolokia-support-springboot` |
| tests               | `spring-boot-starter-webmvc-test`, `spring-boot-starter-security-test`, `spring-boot-testcontainers`, `testcontainers-postgresql` |

</details>

Spring Boot 4.1.2 and Spring Cloud 2025.1.4; all versions [come from the parent](../README.md#parent--bom-chain).

</details>

<a id="run"></a>

## <span style="color:hsl(96,80%,45%)">2. 🚀 <a name="h-02-run-it"><img src="images/icons/heading/README/02-run-it.svg" height="36" align="middle" alt="Run it"></a></span>

Docker must be running. Start the registry first, and `user-service` if you want `/with-user` to find someone:

```bash
# from the repo root
mvn -pl eureka-server spring-boot:run -Dspring-boot.run.profiles=peer1 &
mvn -pl user-service  spring-boot:run &
mvn -pl order-service spring-boot:run

export CURL_CA_BUNDLE=certs/out/ca.crt
curl -u admin:admin https://localhost:8082/api/orders/104
curl -u admin:admin https://localhost:8082/api/orders/101/with-user
curl https://localhost:8082/actuator/health          # public
```

### The database starts by itself

When the service starts, `spring-boot-docker-compose` runs [docker-compose.postgres.yml](../docker-compose.postgres.yml), waits for
Postgres 19 and reads the address and login from the running container. That's why there is no database URL to
configure. The container keeps running when the service stops, because `user-service`, `product-service` and my other projects use it too.

- **`localhost:5432`**, database `postgres`, user and password `admin`. The tables are in the schema `order_service`.
- **To start over with fresh data:** drop this service's schema with
  `docker exec shared-postgres psql -U admin -d postgres -c 'drop schema order_service cascade'`. Flyway creates and
  fills it again at the next start.
- **With `java -jar`** nothing starts the container, because the jar doesn't contain that library. The service then uses
  `POSTGRES_HOST`, `POSTGRES_USER` and `POSTGRES_PASSWORD`, which default to the same database.

The path to the compose file, `docker-compose.postgres.yml`, is relative to the **repo root**. The `pom.xml` sets
that as the working directory for `spring-boot:run`, and IDE run configurations use it anyway. The log file
`logs/order-service.log` lands there as well.

<a id="persistence"></a>

## <span style="color:hsl(270,80%,62%)">3. 🗄️ <a name="h-03-persistence-spring-data-jdbc-flyway"><img src="images/icons/heading/README/03-persistence-spring-data-jdbc-flyway.svg" height="36" align="middle" alt="Persistence: Spring Data JDBC + Flyway"></a></span>

Spring Data JDBC is the small brother of JPA. A row becomes a record and that's it: no Hibernate, no lazy loading, no
tracking of changes. `OrderRepository` extends `ListCrudRepository<Order, Long>` and has no methods of its own.

The table is called `orders`, in the plural, because `ORDER` is a reserved word in SQL. Column names follow from the
field names: `userId` becomes `user_id`.

**Flyway owns the tables.** It runs these files once each, in order, before the application touches the database:

<img src="images/tables/README/persistence-spring-data-jdbc-flyway.webp" width="700" alt="Table: Persistence: Spring Data JDBC + Flyway (V1__create_orders.sql, V2__seed_orders.sql, V3__spring_session.sql)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Persistence: Spring Data JDBC + Flyway -->
| Migration                                                                        | What it does                                                                                                  |
|----------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------|
| [V1__create_orders.sql](src/main/resources/db/migration/V1__create_orders.sql)   | creates `orders`, with a check that `quantity` is above 0; ids are given by hand, there is no sequence         |
| [V2__seed_orders.sql](src/main/resources/db/migration/V2__seed_orders.sql)       | inserts the six orders below                                                                                  |
| [V3__spring_session.sql](src/main/resources/db/migration/V3__spring_session.sql) | creates the tables for [browser sessions](#security), copied from Spring Session; that's why `spring.session.jdbc.initialize-schema` is `never` |

</details>

<img src="images/tables/README/id-user-id-product-quantity.webp" width="700" alt="Table: id, user_id, product, quantity (101, 102, 103, 104, 105, 106)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| id  | user_id | product  | quantity |
|-----|---------|----------|----------|
| 101 | 1       | Keyboard | 1        |
| 102 | 2       | Monitor  | 2        |
| 103 | 1       | Mouse    | 3        |
| 104 | 3       | Laptop   | 1        |
| 105 | 2       | Headset  | 2        |
| 106 | 3       | Webcam   | 1        |

</details>

The users 1 to 3 exist in `user-service`, so `/with-user` finds them.

<a id="caching"></a>

## <span style="color:hsl(48,85%,50%)">4. ⚡ <a name="h-04-the-cache-and-the-job-that-keeps-it-warm"><img src="images/icons/heading/README/04-the-cache-and-the-job-that-keeps-it-warm.svg" height="36" align="middle" alt="The cache, and the job that keeps it warm"></a></span>

Reading one order by its id is the most common request, and orders rarely change. So `order-service` keeps them in
memory, in a Caffeine cache. There are two ways into it: a request that didn't find its order, and a job that loads all
orders in advance.

<img src="images/diagrams/readme-01-the-cache-and-the-job-that-keeps-it-warm.jpg" width="1000" alt="The cache, and the job that keeps it warm">

**The request.** [`OrderService.findById`](src/main/java/com/learning/discovery/order/service/OrderService.java) is
marked `@Cacheable`. Spring looks for the id in the cache first and calls the method only if it isn't there. An unknown
id isn't stored, so an order that is added later is found right away. The list of all orders isn't cached at all.

**The job.** [`OrderCacheRefresher`](src/main/java/com/learning/discovery/order/service/OrderCacheRefresher.java) reads
every order from Postgres and puts it into the cache under its id. It runs at startup, so the first request is
already fast, and then every 5 minutes (`orders.cache.refresh-interval`).

The cache is configured in one line, `maximumSize=1000,expireAfterWrite=10m,recordStats`: at most 1000 entries, each
gone 10 minutes after it was last written, with statistics.

### Why refresh every 5 minutes if entries live for 10?

Because each refresh restarts the 10 minutes. The two numbers together decide what happens to an order when it changes
in the database:

<img src="images/tables/README/why-refresh-every-5-minutes-if-entries-live-for-10.webp" width="700" alt="Table: Why refresh every 5 minutes if entries live for 10? (stays the same, is updated, is deleted, can't be read any more, because the job stopped)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Why refresh every 5 minutes if entries live for 10? -->
| The row …                 | … in the cache                                                                                |
|---------------------------|-----------------------------------------------------------------------------------------------|
| stays the same            | never expires, because it is written again every 5 minutes                                    |
| is updated                | is out of date for at most 5 minutes                                                          |
| is deleted                | isn't written again, and disappears 10 minutes after the last refresh that saw it             |
| can't be read any more, because the job stopped | expires after 10 minutes; from then on requests go to Postgres          |

</details>

This works for a small table. [Q2](#qa-refresher-at-scale) shows what happens with 5 million rows.

### Why the annotations have a class of their own

`@EnableCaching` and `@EnableScheduling` are on
[`CacheSchedulingConfig`](src/main/java/com/learning/discovery/order/config/CacheSchedulingConfig.java), not on the
application class. A `@WebMvcTest` reads the application class but creates no cache, so it would fail with "no
`CacheManager`". It doesn't read other configuration classes, and that keeps the test small.

<a id="calling-user-service"></a>

## <span style="color:hsl(66,80%,50%)">5. 📞 <a name="h-05-calling-user-service"><img src="images/icons/heading/README/05-calling-user-service.svg" height="36" align="middle" alt="Calling user-service"></a></span>

An order only knows a user **id**. For `/with-user`, `order-service` asks `user-service` for the name:

<img src="images/diagrams/readme-02-calling-user-service.jpg" width="868" alt="Calling user-service">

[`UserClient`](src/main/java/com/learning/discovery/order/client/UserClient.java) calls
`https://USER-SERVICE/api/users/{id}`. `USER-SERVICE` isn't a host but a name in the registry: the `@LoadBalanced`
`RestClient` replaces it with an instance
([how that works](../README.md#how-the-gateway-finds-services-via-eureka)). The call goes straight to the service, not
through the gateway.

**A missing user doesn't fail the order.** Whatever goes wrong, `fetchUser` logs `Could not fetch user 1 from
user-service: …` and returns nothing, and the client gets `"user": null` with status `200`. It has to catch two kinds
of exception for that: `RestClientException` when a call fails, and `IllegalStateException`, which the load balancer
throws when no instance is registered.

**How the client is built**, in
[`LoadBalancerConfig`](src/main/java/com/learning/discovery/order/config/LoadBalancerConfig.java):

- **Two builders.** One is `@LoadBalanced`, for `UserClient`. The other is plain and `@Primary`, because the Eureka
  client needs an HTTP client too and must not get the load-balanced one
  ([root FAQ 12.12](../README.md#faq-primary-restclient-builder)).
- **Timeouts:** 5 seconds to connect, 30 seconds to read. Without them the JDK client waits forever. 30 seconds is
  still long, and [root FAQ 12.11](../README.md#faq-slow-downstream-cascade) shows what a slow `user-service` does to
  this service.
- **Identity:** the call carries this service's certificate, `CN=order-service`, and the shared login.
- **Tracing:** the builder has the `ObservationRegistry`, so the call shows up in Zipkin as part of the request.

<a id="security"></a>

## <span style="color:hsl(0,80%,60%)">6. 🔐 <a name="h-06-security-and-sessions"><img src="images/icons/heading/README/06-security-and-sessions.svg" height="36" align="middle" alt="Security and sessions"></a></span>

Certificates and passwords work as in every service ([root README](../README.md#security-and-sba-features)). A caller
with a certificate must be `gateway-service` or `admin-server`. What is special here is the **login form**, which exists
to show sessions.

[SecurityConfig](src/main/java/com/learning/discovery/order/config/SecurityConfig.java) switches on both ways to log in:

```java
http
    .authorizeHttpRequests(auth -> auth
        .requestMatchers(security.publicPaths().toArray(String[]::new)).permitAll()   // app.security.public-paths
        .anyRequest().authenticated())
    .httpBasic(Customizer.withDefaults())
    .formLogin(Customizer.withDefaults())
    .csrf(csrf -> csrf.ignoringRequestMatchers("/api/**", "/actuator/**"))
    .build();
```

- **A program** sends its password with every request (HTTP Basic). No session is created. Without a password it gets
  `401`.
- **A browser** is sent to `/login`. After that a cookie identifies it, and the **session** behind the cookie remembers
  who is logged in.

CSRF protection guards the login form. It is off for `/api/**` and `/actuator/**`, whose callers have no token to send.
[Q4](#qa-jdbc-session-cost) explains why that becomes a risk with the first `POST` endpoint.

### Sessions in Postgres

Normally Tomcat keeps sessions in memory. `spring-boot-starter-session-jdbc` stores them in Postgres instead
(`SPRING_SESSION`, from migration V3), so they survive a restart and could be shared by several instances.

To see one, log in at https://localhost:8082/login, then ask for it by user name:

```bash
curl -u admin:admin 'https://localhost:8082/actuator/sessions?username=admin'
```

The *Sessions* page in Spring Boot Admin does the same. Deleting a session there logs that browser out.

<a id="actuator"></a>

## <span style="color:hsl(170,80%,45%)">7. 📊 <a name="h-07-health-checks-metrics-and-jobs"><img src="images/icons/heading/README/07-health-checks-metrics-and-jobs.svg" height="36" align="middle" alt="Health checks, metrics and jobs"></a></span>

The [root README](../README.md#actuator-endpoints) lists the endpoints all modules share. `order-service` alone has
`caches`, `scheduledtasks`, `sessions` and `flyway`, and it adds two health checks and two metrics of its own.

**Health checks** (`/actuator/health`):

- `ordersCache` is `UP` once the cache is filled, with the number of entries and the time of the last refresh.
- `userService` shows how many instances of `user-service` are registered.

Both report `UNKNOWN` when there is nothing to show, never `DOWN`. The service still works without a cache and without
`user-service`, so neither may mark it as broken. **Postgres is different:** it is part of `/actuator/health/readiness`,
and without it the service isn't ready. [Q3](#qa-postgres-outage-readiness) discusses whether that is a good idea.

**Metrics** (`/actuator/metrics/{name}`):

<img src="images/tables/README/metrics-actuator-metrics-name.webp" width="700" alt="Table: Metrics (/actuator/metrics/{name}) (orders.cache.refresh, orders.db.reads{op=findAll|findById}, cache.gets{result=hit|miss}, cache.size)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Metrics (/actuator/metrics/{name}) -->
| Metric                                       | Type                     | Meaning                                                           |
|----------------------------------------------|--------------------------|-------------------------------------------------------------------|
| `orders.cache.refresh`                       | Timer                    | duration/count of each `OrderCacheRefresher` run                  |
| `orders.db.reads{op=findAll\|findById}`      | Counter                  | reads that reached Postgres — `findById` only counts cache misses |
| `cache.gets{result=hit\|miss}`, `cache.size` | Caffeine (`recordStats`) | built-in cache statistics                                         |

</details>

Compare `orders.db.reads` for `findById` with the number of requests to see how well the cache works.

<a id="quartz-logging-config"></a>

**Two schedulers, on purpose.** Spring's `@Scheduled` runs the cache refresh and appears under `scheduledtasks`. Quartz
runs [`HeartbeatJob`](src/main/java/com/learning/discovery/order/job/HeartbeatJob.java), which logs one line a minute
and appears under `quartz`, where it can be paused or started by hand. Its schedule is kept in memory, so every
instance runs it. [Q6](#qa-exactly-once-job) shows what a real job would need.

<a id="tests"></a>

## <span style="color:hsl(140,70%,45%)">8. 🧪 <a name="h-08-tests"><img src="images/icons/heading/README/08-tests.svg" height="36" align="middle" alt="Tests"></a></span>

```bash
mvn -pl order-service verify      # needs Docker for the integration test, but no registry
```

**[`OrderControllerTest`](src/test/java/com/learning/discovery/order/controller/OrderControllerTest.java)** starts only
the web layer, with the real security rules. The service and `UserClient` are mocks:

<img src="images/tables/README/tests.webp" width="860" alt="Table: Tests (getOrdersReturnsSeedList, getOrderByIdReturnsMatch, getOrderByUnknownIdReturns404ProblemDetail, nonNumericIdReturns400ProblemDetail, getOrderWithUserEnrichesFromUserService, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Tests -->
| Test                                                        | Checks                                                                        |
|-------------------------------------------------------------|-------------------------------------------------------------------------------|
| `getOrdersReturnsSeedList`                                  | `GET /api/orders` → 200, 3 items, first product `Keyboard`                    |
| `getOrderByIdReturnsMatch`                                  | `GET /api/orders/102` → `Monitor`, quantity 2                                 |
| `getOrderByUnknownIdReturns404ProblemDetail`                | `GET /api/orders/999` → 404 ProblemDetail, `detail` "Order 999 not found"     |
| `nonNumericIdReturns400ProblemDetail`                       | `GET /api/orders/abc` → 400 ProblemDetail                                     |
| `getOrderWithUserEnrichesFromUserService`                   | `/api/orders/101/with-user` → `order.product = Keyboard`, `user.name = Alice` |
| `getOrderWithUserWhenUserServiceUnreachableReturnsNullUser` | `fetchUser` empty → 200, `order` present, `user` absent                       |
| `getOrdersWithoutCredentialsReturns401`                     | `@WithAnonymousUser` + `Accept: application/json` → 401                       |
| `unexpectedExceptionReturns500ProblemDetailWithoutStackTrace` | `fetchUser` throws → 500 ProblemDetail with a generic `detail`, no internals |

</details>

**[`UserClientTest`](src/test/java/com/learning/discovery/order/client/UserClientTest.java)** runs the real load
balancer against a registry without any `user-service`, and expects "no user" instead of an exception.

**[`ClientCertificateSubjectFilterTests`](src/test/java/com/learning/discovery/order/config/ClientCertificateSubjectFilterTests.java)**
check who may call: an allowed certificate, a wrong one, and none.

**[`OrderServiceApplicationIT`](src/test/java/com/learning/discovery/order/OrderServiceApplicationIT.java)** starts the
whole service with a throwaway Postgres from Testcontainers, so the Flyway migrations are tested too:

<img src="images/tables/README/test-checks.webp" width="860" alt="Table: Test, Checks (fullStackReturnsFlywaySeededOrdersOverHttp, schedulerWarmsOrdersCacheOnStartup, unknownOrderReturns404, ordersWithoutCredentialsReturns401, wrongPasswordReturns401, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Test                                         | Checks                                                                                                                                                                   |
|----------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `fullStackReturnsFlywaySeededOrdersOverHttp` | `GET /api/orders` with `admin:admin` → 6 rows from V2                                                                                                                    |
| `schedulerWarmsOrdersCacheOnStartup`         | `cacheManager.getCache("orders").get(104L)` is non-null without any request                                                                                              |
| `unknownOrderReturns404`                     | `GET /api/orders/999` → 404                                                                                                                                              |
| `ordersWithoutCredentialsReturns401`         | anonymous → 401                                                                                                                                                          |
| `wrongPasswordReturns401`                    | `admin:wrong` → 401                                                                                                                                                      |
| `quartzEndpointListsHeartbeatJob`            | `/actuator/quartz/jobs` → `groups.demo.jobs[0] = heartbeatJob`                                                                                                           |
| `actuatorExposesSbaEndpoints`                | `/actuator` links include `httpexchanges`, `auditevents`, `sbom`, `quartz`, `jolokia`, `sessions` (not `startup` — only `main()` installs `BufferingApplicationStartup`) |
| `sessionsEndpointIsBackedByJdbcRepository`   | `/actuator/sessions?username=admin` → `sessions` is an array                                                                                                             |
| `healthShowsCustomIndicatorsAndProbes`       | `ordersCache` UP with 6 entries, `userService` UNKNOWN, `liveness`/`readiness` groups public                                                                             |
| `infoShowsAppJavaOsAndProcess`               | anonymous `/actuator/info` → `app.name`, `app.tier`, `java`, `os`, `process`                                                                                             |
| `customMetricsAreRegistered`                 | `orders.cache.refresh` timer and `orders.db.reads{op:findAll}` counter recorded                                                                                          |
| `healthEndpointReportsUpWithoutCredentials`  | anonymous `/actuator/health` → `status: UP`                                                                                                                              |
| `openApiSpecIsPublicAndDeclaresBasicAuth`    | anonymous `/v3/api-docs` → `basicAuth` scheme, server URL `/`, documented 404 on `/api/orders/{id}`                                                                      |
| `swaggerUiIsPublic`                          | anonymous `/swagger-ui.html` → 2xx                                                                                                                                       |

</details>

<a id="gotchas"></a>

## <span style="color:hsl(220,80%,62%)">9. 🛠️ <a name="h-09-gotchas-and-troubleshooting"><img src="images/icons/heading/README/09-gotchas-and-troubleshooting.svg" height="36" align="middle" alt="Gotchas and troubleshooting"></a></span>

<img src="images/tables/README/gotchas-and-troubleshooting.webp" width="738" alt="Table: Gotchas and troubleshooting (No Docker Compose file found / … docker-compose.yaml does not exist, Bind for 0.0.0.0:5432 failed: port is already allocated, No host port mapping found / datasource not …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Gotchas and troubleshooting -->
| Symptom                                                                           | Cause                                                                                                                                            | Fix                                                                                                                      |
|-----------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------|
| `No Docker Compose file found` / `… docker-compose.yaml does not exist`           | Started with a working directory other than the repo root (e.g. the module, `$MODULE_WORKING_DIR$`)                                              | Set the run config's working directory to the project root, or override `spring.docker.compose.file=docker-compose.yaml` |
| `Bind for 0.0.0.0:5432 failed: port is already allocated`                         | Another/stale container (often from a different Compose project) holds 5432                                                                      | `docker ps --filter publish=5432`, then `docker rm -f <id>`; or `docker compose down` in the directory that started it   |
| `No host port mapping found` / datasource not configured                          | The compose service publishes no host port, so Boot can't build a JDBC URL                                                                       | Keep `ports: - "5432:5432"` in [docker-compose.yml](../docker-compose.yml)                                                |
| Startup fails connecting to Docker                                                | Docker daemon not running                                                                                                                        | Start Docker; under `spring-boot:run`/IDE compose support aborts startup — the `POSTGRES_*` fallback only applies to `java -jar` |
| `401` on `/api/**` or actuator                                                    | Missing/wrong Basic credentials, or `ACTUATOR_USER/PASSWORD` set differently in this process vs. the caller                                      | `curl -u admin:admin …`; keep the env vars identical across all modules                                                  |
| `/with-user` returns `"user": null`                                               | `user-service` is down, not yet known to this service (up to a minute after it starts), or rejected the credentials                              | Look for `Could not fetch user …` in the log: the message says which it was                                                |
| SBA Sessions view empty                                                           | Only Basic-auth traffic so far — Basic creates no session                                                                                        | Log in at https://localhost:8082/login, then search username `admin`                                                      |
| SBA has no Startup view in tests                                                  | `BufferingApplicationStartup` is only set in `main()`                                                                                            | Expected                                                                                                                 |
| Changed `orders.cache.refresh-interval` + `/actuator/refresh`, interval unchanged | `@Scheduled(fixedRateString=…)` is resolved once when the task is registered; refresh only re-binds `@ConfigurationProperties` / `@RefreshScope` | Restart the app (SBA "Restart" works)                                                                                    |
| Deleted a row but `GET /api/orders/{id}` still returns it                         | Cache entry lives until its 10 m TTL after the last refresh                                                                                      | Wait ≤ 10 min, or clear the `orders` cache via SBA / `DELETE /actuator/caches/orders`                                    |

</details>

<a id="qa"></a>

## <span style="color:hsl(350,80%,62%)">10. ❓ <a name="h-10-q-a"><img src="images/icons/heading/README/10-q-a.svg" height="36" align="middle" alt="Q&amp;A"></a></span>

<a id="qa-sba-call-options"></a>

**Q1. What are the different ways Spring Boot Admin can call `order-service`, and what does `order-service` need for each?**

Spring Boot Admin always pulls: `admin-server` calls the actuator of `order-service`, never the other way round. The
ways differ in how it finds the address and how it logs in.

- **Address:** from Eureka (used here), from the service itself (SBA client), from a fixed list, or from Kubernetes.
- **Login:** Basic with credentials from the registry (used here), Basic with credentials kept in `admin-server`, an
  OAuth2 token, an API key, a client certificate (used here as well), or the network alone.

For the way used here, `order-service` needs three things: its credentials in the Eureka metadata (`user.name`,
`user.password`), the endpoints listed in `management.endpoints.web.exposure.include`, and
`CN=admin-server,OU=learning-spring-cloud` among the allowed certificate subjects.

[Ways for Spring Boot Admin to call a service](../docs/spring-boot-admin-connection.md) compares all of them, with the
configuration for each side.

<a id="qa-refresher-at-scale"></a>

**Q2. 🔥 The `orders` table grows from 6 rows to 5 million. What does `OrderCacheRefresher` do to the heap, Postgres and
the hit rate with `maximumSize=1000`?**

- ***Every 5 minutes it loads the whole table into memory to fill a cache that holds 0.02 % of it.*** The refresh
  ([section 4](#caching)) is `orderRepository.findAll()` (a fully materialised `List`), followed by one `put` per row.
- ***Heap*** — two full copies at once:
  - ***pgjdbc buffers the whole result set*** by default. It only streams with a cursor when autocommit is off and
    a fetch size is set, and neither is true here.
  - ***Then the `List<Order>`*** — each record holds two boxed `Long`s and a `String`, so roughly 100–150 bytes per
    row. That's several hundred MB per copy, then a burst of garbage when the run ends. Expect long GC pauses or
    `OutOfMemoryError` on a default-sized heap.
- ***Postgres*** — a full sequential scan of 5M rows every 5 minutes, from ***each instance***. Three instances means
  three scans per cycle, sending gigabytes over the wire.
- ***Scheduler*** — Boot's default task scheduler has ***one thread*** (`spring.task.scheduling.pool.size: 1`). A run
  longer than 5 minutes delays the next one, because `fixedRate` doesn't overlap on a single thread. It also
  blocks every other `@Scheduled` method in the app.
- ***Hit rate*** — 5M puts into 1,000 slots. Caffeine's W-TinyLFU admission is scan-resistant, so the hot set may
  survive, but nearly all of the refresh work is thrown away. Entries for hot orders also aren't guaranteed to be
  the ones kept.
- ***Health lies quietly*** — `OrdersCacheHealthIndicator` reports UP as long as there is at least one entry, with
  `lastRefreshCount: 5000000`. Nothing flags that the design no longer fits.
- ***Fix***:

<img src="images/tables/README/fix.webp" width="700" alt="Table: Fix (Drop the full refresh; let @Cacheable fill on demand, plus refreshAfterWrite with a CacheLoader bean (Boot attaches it to the CaffeineCacheManager), Warm only the hot set (e.g. orders from the last N …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Fix -->
| Option                                                                   | Trade-off                                                                       |
|--------------------------------------------------------------------------|---------------------------------------------------------------------------------|
| ***Drop the full refresh; let `@Cacheable` fill on demand***, plus `refreshAfterWrite` with a `CacheLoader` bean (Boot attaches it to the `CaffeineCacheManager`) | only keys that are actually read get reloaded, asynchronously; the first read of a key is a miss |
| Warm only the hot set (e.g. orders from the last N days, or the top N ids by access) | needs a definition of "hot"; still a query per cycle                     |
| Page through with keyset pagination (`id > :last ORDER BY id LIMIT 1000`) | bounded memory, but still a full scan and pointless once the table ≫ cache size |
| Event-driven invalidation (write → evict/put) instead of polling          | needs a write path and a broadcast across instances ([Q5](#qa-create-order-design)) |

</details>

- ***Interview point*** — a cache warmer that loads "everything" only makes sense while everything fits in the
  cache. Revisit it when `table rows / maximumSize` grows past about 1.

<a id="qa-postgres-outage-readiness"></a>

**Q3. 🔥 Postgres is down for two minutes. What do readiness, Eureka, the gateway and callers see, and should `db` be
in the readiness group?**

- ***Readiness turns DOWN, but nothing in this stack routes on readiness, so traffic keeps coming.*** That's lucky
  here: the cache can still serve most reads.

<img src="images/tables/README/q-a.webp" width="700" alt="Table: Q&amp;A (/actuator/health/readiness, /actuator/health/liveness, /actuator/health → SBA, Eureka status, Gateway, GET /api/orders/{id}, cached id, GET /api/orders, cache misses)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Q&A -->
| Observer                              | What it sees                                                                                                   |
|---------------------------------------|----------------------------------------------------------------------------------------------------------------|
| `/actuator/health/readiness`          | DOWN (`include: readinessState,db`)                                                                            |
| `/actuator/health/liveness`           | UP. Correct: a restart can't fix the DB                                                                        |
| `/actuator/health` → SBA              | DOWN with a 503 body, so SBA shows DOWN, not OFFLINE                                                           |
| Eureka status                         | still UP: `eureka.client.healthcheck.enabled` isn't set, so actuator health isn't propagated                   |
| Gateway                               | keeps routing `/api/orders/**` here                                                                            |
| `GET /api/orders/{id}`, cached id     | ***200***. Entries live 10 min after the last successful refresh, and the failed refreshes just log errors     |
| `GET /api/orders`, cache misses       | each request blocks for Hikari's `connection-timeout` (default 30 s), then returns 500 from `ApiExceptionHandler` |

</details>

- ***The hidden danger is thread exhaustion, not the errors.*** 200 Tomcat threads ÷ 30 s per miss ≈ ***7 misses/s***
  before every thread is stuck waiting for a connection. After that, even cache hits queue. Set Hikari
  `connection-timeout` to a couple of seconds so misses fail fast with 503.
- ***Should `db` be in readiness?*** It depends on who reads readiness:
  - ***Kubernetes*** removes every pod from the Service when readiness fails. A shared dependency in readiness
    takes ***all replicas out at once***, which turns a partial outage (misses fail) into a total one (hits fail
    too). It also gives you no way to return a useful 503.
  - ***Eureka with `healthcheck.enabled: true`*** behaves the same way: all instances go DOWN, and the gateway
    returns 503 for everything.
  - ***Keep `db` in readiness*** only if the service is useless without the DB. Then removing it from rotation is
    honest, and callers fail over to a fallback or another region.
- ***This service can degrade (cache + `user: null`), so take `db` out of readiness***. Keep it in
  `/actuator/health` for dashboards. Handle the DB outage in code: fast timeouts, a circuit breaker around the
  repository, and `503 + Retry-After`.
- ***Restart trap*** — Flyway runs at startup and needs Postgres, so an instance restarted during the outage can't
  start at all. That's another reason liveness must never include `db`.

<a id="qa-jdbc-session-cost"></a>

**Q4. 🔥 What does Spring Session JDBC cost at 3 instances and 10× browser users, and what risk hides in
`csrf.ignoringRequestMatchers("/api/**")` once sessions exist?**

- ***Every request from a logged-in browser becomes database traffic on the same Postgres and pool as the orders.***
  Spring Session reads the session row and its attributes, then writes `LAST_ACCESS_TIME` / `EXPIRY_TIME` back
  ([section 6](#security)).
- ***Costs***:
  - ***Per request*** — a SELECT (session + attributes) and an UPDATE. 1,000 active browser users at 1 req/s means
    roughly 2,000 extra statements/s, all through Hikari's default pool of 10 connections that orders also use. When
    the session store slows down, order reads slow down with it.
  - ***Cleanup*** — the expired-session job runs on a cron (default every minute) on ***every instance***, so three
    instances issue overlapping `DELETE … WHERE EXPIRY_TIME < ?` against the same index.
  - ***Coupling*** — a DB outage now also breaks authentication for every session-based request
    ([Q3](#qa-postgres-outage-readiness)).
  - ***Serialisation*** — the `SecurityContext` is stored as JDK-serialised bytes in `ATTRIBUTE_BYTES`. During a
    rolling upgrade that changes Spring Security, old and new instances may not deserialise each other's sessions.
    Check the compatibility notes for that upgrade, or switch to JSON serialisation.
- ***Basic-auth API calls create no sessions***, so service-to-service traffic (gateway, SBA, `UserClient` callers)
  costs nothing here. The cost is only from browser logins, which exist purely to demo `/actuator/sessions`.
- ***The CSRF trap*** — CSRF is ignored for `/api/**` on the assumption that API clients are stateless. A browser
  that logged in through `/login` sends the `SESSION` cookie to `/api/**` too, so cookie-authenticated API calls get
  no CSRF protection. Today every `/api/**` endpoint is a GET, so there is nothing to forge. ***The first `POST /api/orders`
  becomes forgeable***, limited only by the cookie's `SameSite=Lax` default and its same-site caveats
  ([admin-server Q8](../admin-server/README.md#qa-csrf-exemption-scope)).
- ***Better design***:

<img src="images/tables/README/better-design.webp" width="700" alt="Table: Better design (API, Browser UI, if any, Shared sessions, Keep JDBC sessions)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Better design -->
| Need                   | Choice                                                                                           |
|------------------------|--------------------------------------------------------------------------------------------------|
| API                    | stateless (`SessionCreationPolicy.STATELESS`), Basic → bearer tokens; CSRF not needed for header auth |
| Browser UI, if any     | a separate filter chain for UI paths with CSRF on                                                 |
| Shared sessions        | a store with native TTL (Redis) instead of the business database: no cleanup cron, separate failure domain |
| Keep JDBC sessions     | a separate pool or database, and cleanup on one instance only                                     |

</details>

<a id="qa-create-order-design"></a>

**Q5. 🔥🔥 Add `POST /api/orders` that checks the user exists. Design it for client retries, 3 instances with local
caches and a flaky `user-service`.**

***Make the write idempotent with a client key, decide explicitly what "user check failed" means, and accept that
local caches need either broadcast invalidation or nothing mutable in them.*** The current code has three traps:
`orders.id` has no generator (`BIGINT PRIMARY KEY` in V1), `UserClient` maps ***every*** failure to `Optional.empty()`,
and each instance has its own Caffeine cache.

- ***Idempotency*** — the client sends an `Idempotency-Key` header. Insert the order and a row in
  `idempotency_keys(key PRIMARY KEY, request_hash, response, created_at)` ***in one transaction***.
  - A retry with the same key returns the stored response, even if the first response was lost after commit.
  - The same key with a different body → `422`. A concurrent duplicate hits the primary key → wait, then return
    the stored result.
- ***Id generation*** — Flyway V4: `GENERATED BY DEFAULT AS IDENTITY` starting above the seeded 106, or
  application-generated UUIDv7 if ids must exist before the insert (for example, to put them in events).
- ***User check — what `UserClient` must distinguish*** (today 404, 401, 5xx and timeout all look the same):

<img src="images/tables/README/user-service-answer-order-api-should.webp" width="700" alt="Table: user-service answer, Order API should (200, 404, 401/403, 5xx / timeout / open breaker)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| `user-service` answer | Order API should                                  |
|-----------------------|---------------------------------------------------|
| 200                   | accept → `201 Created` + `Location`                |
| 404                   | `422` "unknown user" (a client error, don't retry) |
| 401/403               | `500` + alert: our credentials broke, not the client's fault |
| 5xx / timeout / open breaker | `503 + Retry-After`, ***or*** accept as `PENDING` and validate asynchronously |

</details>

- ***Sync vs async validation*** — sync means order availability can never be higher than `user-service`
  availability (and the slow-dependency cascade from root
  [FAQ 12.11](../README.md#faq-slow-downstream-cascade) now affects writes). Async (`PENDING` → `CONFIRMED`/`REJECTED`)
  keeps orders writable but pushes a state machine onto the client. A third option is a local read model of user ids
  fed by user events: fast and independent, but eventually consistent (a user deleted a second ago can still order).
- ***Caches across 3 instances***:
  - ***Creates are safe*** — misses aren't cached (`unless = "#result == null"`), so a new order is a DB hit on any
    instance and shows up right away.
  - ***Updates and cancellations aren't*** — the instance that wrote can `@CachePut`, but the other two serve the
    old order for up to 5 min (until the refresher runs). Either broadcast invalidations (Postgres
    `LISTEN/NOTIFY`, a Kafka topic, Redis pub/sub), move to a shared cache, or don't cache mutable state at all.
- ***Telling other services*** — write an `OrderPlaced` row to an ***outbox table in the same transaction***, and
  relay it with a poller or CDC. Delivery is at least once, so consumers de-duplicate on the order id.

<img src="images/diagrams/readme-03-q-a.jpg" width="1000" alt="Q&amp;A">

- ***Security*** — this is the first unsafe `/api/**` method, so the CSRF and session issue in
  [Q4](#qa-jdbc-session-cost) becomes real. Use stateless auth for this API.
- ***Monitor*** — idempotent replays per minute (a spike means clients are timing out), `PENDING` age, outbox lag,
  and 503s caused by `user-service`.

<a id="qa-exactly-once-job"></a>

**Q6. 🔥🔥 Turn `HeartbeatJob` into a nightly billing job that must run exactly once across 3 instances, survive a node
crash mid-run and never double-bill.**

***No scheduler gives you exactly once. Get "one node at a time, re-run on failure" from a clustered scheduler, then
make the job idempotent so a re-run bills nothing twice.*** Today `spring.quartz.job-store-type: memory`, so each
instance has its own scheduler and the job runs ***3×***.

- ***Step 1 — one firing per trigger, cluster-wide.*** Switch Quartz to a clustered JDBC store:

```yaml
spring:
  quartz:
    job-store-type: jdbc
    jdbc:
      initialize-schema: never          # QRTZ_* tables via Flyway, like V3__spring_session.sql
    properties:
      org.quartz.scheduler.instanceId: AUTO
      org.quartz.jobStore.isClustered: true
      org.quartz.jobStore.clusterCheckinInterval: 10000
```

  - Nodes take a row lock in `QRTZ_LOCKS` to acquire a trigger, so only one node fires each occurrence.
  - Annotate the job `@DisallowConcurrentExecution` (no overlap, cluster-wide with a JDBC store) and give the
    `JobDetail` `.requestRecovery(true)`. When a node stops checking in, another node re-runs its in-flight jobs.
  - Keep node clocks in sync with NTP. Quartz clustering relies on it.
- ***Step 2 — what recovery means*** — the crashed node may have billed 40 % of customers. Recovery re-runs the
  ***whole*** job, so delivery is ***at least once*** by design.
- ***Step 3 — idempotent job***:
  - A `billing_run(period PRIMARY KEY, status, started_at, finished_at)` row: the run for `2026-10` either exists or
    it doesn't.
  - `invoice UNIQUE (customer_id, period)`: a re-run skips customers already invoiced (`INSERT … ON CONFLICT DO
    NOTHING`).
  - Process in chunks with a checkpoint, so recovery resumes instead of starting over.
  - Side effects outside the DB (charging a card, sending email) go through an outbox with an idempotency key sent
    to the payment provider. Never call them directly from the loop.
- ***Missed runs*** — if every node is down at 02:00, the misfire instruction decides what happens at startup:
  fire now (catch up) or skip. For billing, catch up. The idempotent run makes that safe.
- ***Alternatives***:

<img src="images/tables/README/alternatives.webp" width="700" alt="Table: Alternatives (Quartz clustered JDBC (above), ShedLock on @Scheduled, Kubernetes CronJob (concurrencyPolicy: Forbid), Leader election (one node runs everything))">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Alternatives -->
| Option                                  | Good for                         | Watch out                                                                  |
|-----------------------------------------|----------------------------------|----------------------------------------------------------------------------|
| Quartz clustered JDBC (above)           | jobs that are already Quartz, misfire policies, SBA Quartz view | more tables, row-lock contention with many triggers                         |
| ShedLock on `@Scheduled`                | simple "only one node" locking   | if a run outlasts `lockAtMostFor`, a second node starts: overlap            |
| Kubernetes `CronJob` (`concurrencyPolicy: Forbid`) | jobs separate from the service | still at least once; pod start latency; a separate deployable               |
| Leader election (one node runs everything) | many small jobs               | failover delay, and one node does all the work                             |

</details>

- ***Don't "fix" `OrderCacheRefresher` the same way*** — it fills a ***per-instance*** Caffeine cache, so it has to run
  on every instance. Cluster-locking it would leave two caches cold.
- ***Monitor*** — a `last_success_timestamp` gauge per job with an alert if it's older than 26 h, run duration, and
  rows skipped by `ON CONFLICT` (a non-zero count means a re-run happened).
