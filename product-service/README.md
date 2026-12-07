# <span style="color:hsl(28,80%,58%)">product-service</span>

<a id="table-of-contents"></a>
## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🧭 [Overview](#overview)
2. 🚀 [Run and credentials](#run-and-credentials)
3. 📇 [Eureka registration](#eureka-registration)
4. 🔐 [Security in detail](#security-in-detail)
5. 📊 [Actuator endpoints and SBA views](#actuator-endpoints)
6. ⏰ [Quartz job, file logging and application.yml](#quartz-logging-config)
7. 🧪 [Tests](#tests)
8. ⚠️ [Gotchas](#gotchas)
9. ❓ [Q&A](#qa)
    - 9.1 [What are the different ways Spring Boot Admin can call `product-service`, and what does `product-service` need for each?](#qa-sba-call-options)
    - 9.2 🔥 [Prices are `BigDecimal` in Java and `NUMERIC(10,2)` in Postgres — where can money still go wrong between the database and a browser?](#qa-money-bigdecimal-pitfalls)
    - 9.3 🔥 [The catalogue is identical for every caller and read far more than it changes — why does nothing cache it today, and where would you cache it, given Basic auth on `/api/**`?](#qa-http-caching-basic-auth)
    - 9.4 🔥 [`/actuator/jolokia` is exposed, with CSRF off for `/actuator/**` — what can a caller with the credentials actually do to the JVM, and how do you lock it down?](#qa-jolokia-attack-surface)
    - 9.5 🔥🔥 [Add a `currency` column and rename `name` to `title` while 2 instances keep serving — design the Flyway migrations for zero downtime and rollback](#qa-zero-downtime-schema-change)
    - 9.6 🔥🔥 [Orders store the product as free text (`'Keyboard'`) with no id and no price — redesign how `order-service` references `product-service` data](#qa-order-product-reference)

Part of the [learning-spring-cloud](../README.md) demo: a small Spring MVC
service that serves a product catalogue from its own Postgres, registers with Eureka, sits behind
`gateway-service`, and exposes enough actuator endpoints to light up almost
every Spring Boot Admin (SBA) view. Shared setup that applies to every module (parent/BOM chain, run order, the full SBA
view matrix) lives in the
[root README](../README.md); this file covers only what `product-service` itself does.

> 🔒 ***HTTPS only*** on `:8083` (`server.ssl.bundle: ${app.tls.server-bundle}` → bundle `service-identity`); registers in Eureka as `https://127.0.0.1:8083`
> (`secure-port-enabled`, `ip-address`), and calls the registry over mutual TLS with its own certificate,
> `CN=product-service`, from the same bundle ([`EurekaClientTlsConfig`](src/main/java/com/learning/discovery/product/config/EurekaClientTlsConfig.java)).
> Callers authenticate with their own certificate too (mutual TLS, `server.ssl.client-auth: want`): [`ClientCertificateSubjectFilter`](src/main/java/com/learning/discovery/product/config/ClientCertificateSubjectFilter.java) allows the subjects in
> `app.tls.client-cert.allowed-subjects` (`gateway-service`, `admin-server`), answers any other certificate with `403`, and lets certificate-less
> callers (browser, curl) through to Basic/form login.
> Run `./certs/generate-certs.sh` once; `curl` needs `--cacert certs/out/ca.crt`. Full guide: root [§9](../README.md#https).

<a id="overview"></a>

<a id="1--overview"></a>
## <span style="color:hsl(201,80%,58%)">1. 🧭 <a name="h-01-overview"><img src="images/icons/heading/README/01-overview.svg" height="36" align="middle" alt="Overview"></a></span>

- ***Role*** — Eureka client and REST microservice; registered as `PRODUCT-SERVICE`, reached directly on `:8083` or
  through the gateway route `/api/products/**` → `lb://PRODUCT-SERVICE`
  (see [root §6](../README.md#how-the-gateway-finds-services-via-eureka)).
- ***Port*** — `8083` (`server.port` in [application.yml](src/main/resources/application.yml)).
- ***Data source*** — ***Postgres*** (host port 5436, started by `spring-boot-docker-compose` from
  [docker-compose.yaml](docker-compose.yaml)) through Spring Data JDBC: `ProductRepository extends
  ListCrudRepository<Product, Long>`; table `products` created and seeded by Flyway (`db/migration/V1__create_products.sql`,
  `V2__seed_products.sql`). Nothing is ever written by the API.
- ***Model*** — a Java `record` [Product.java](src/main/java/com/learning/discovery/product/model/Product.java):
  `@Table("products") Product(@Id Long id, String name, BigDecimal price)`.

**Stack (as of 2026)** — versions come from the parent chain in [../pom.xml](../pom.xml); the banner prints Spring Cloud
`2025.1.2`, and the root README links Spring Boot `4.1.x` sources.

| Dependency ([pom.xml](pom.xml))                                               | Why it is here                                                                                                               |
|-------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------|
| `spring-boot-starter-webmvc`                                                  | Servlet (Tomcat) REST controller                                                                                             |
| `spring-boot-starter-actuator`                                                | `/actuator/**` endpoints consumed by SBA                                                                                     |
| `spring-boot-starter-opentelemetry`                                           | Traces over OTLP to [../zipkin-server](../zipkin-server/README.md)                                                           |
| `spring-cloud-starter-netflix-eureka-client`                                  | Registration with `eureka-server`; also brings Spring Cloud Context (`restart`, `refresh`, `env` POST)                       |
| `spring-cloud-starter-loadbalancer`                                           | On the classpath for consistency with the other clients; ***product-service makes no outbound calls***, so it is unused here |
| `spring-boot-starter-data-jdbc`, `spring-boot-starter-flyway`, `flyway-database-postgresql`, `postgresql`, `spring-boot-docker-compose` (optional) | Postgres catalogue: repository, migrations + seed, local DB from Docker Compose |
| `spring-boot-starter-security`                                                | HTTP Basic, one in-memory user                                                                                               |
| `spring-boot-starter-quartz`                                                  | Demo `HeartbeatJob` → `/actuator/quartz`                                                                                     |
| `org.jolokia:jolokia-support-springboot` **2.6.3**                            | `/actuator/jolokia` → SBA JMX view (version from `learning-bom` 3.1.0, no `<version>` in the pom)                            |
| `springdoc-openapi-starter-webmvc-ui`                                         | Swagger UI + `/v3/api-docs`                                                                                                  |
| `lombok` (optional)                                                           | `@Slf4j` on the Quartz job                                                                                                   |
| `spring-boot-starter-webmvc-test`, `spring-boot-starter-security-test` (test) | `@WebMvcTest`, `MockMvc`, `RestTestClient`, `@WithMockUser`                                                                  |
| `spring-boot-testcontainers`, `testcontainers-junit-jupiter`, `testcontainers-postgresql` (test) | throwaway Postgres for the IT                                                             |

**REST API** (all `GET`, all require Basic auth):

| Method + path            | Returns                      | Errors                                                                                      |
|--------------------------|------------------------------|---------------------------------------------------------------------------------------------|
| `GET /api/products`      | JSON array of all products (6 seeded) | `401` without credentials                                                          |
| `GET /api/products/{id}` | single product               | `404` via `ResponseStatusException` (`"Product {id} not found"`, `application/problem+json`), `401` without credentials |

Seed data:

| id  | name     | price  |
|-----|----------|--------|
| 201 | Keyboard | 49.99  |
| 202 | Monitor  | 199.99 |
| 203 | Mouse    | 19.99  |
| 204 | Laptop   | 999.00 |
| 205 | Headset  | 79.50  |
| 206 | Webcam   | 59.90  |

- ***Swagger UI*** — https://localhost:8083/swagger-ui.html (spec at `/v3/api-docs`); both are public, but "Try it out"
  calls to `/api/**` still need credentials.
- ***Banner*** — [banner.txt](src/main/resources/banner.txt) prints project metadata, Boot/Java versions and the Swagger
  URL at startup.

<a id="run-and-credentials"></a>

<a id="2--run-and-credentials"></a>
## <span style="color:hsl(256,80%,58%)">2. 🚀 <a name="h-02-run-and-credentials"><img src="images/icons/heading/README/02-run-and-credentials.svg" height="36" align="middle" alt="Run and credentials"></a></span>

- ***Start `eureka-server` first*** (see [root run order](../README.md#run-order)), then:

```bash
cd learning-spring-cloud
mvn -pl product-service spring-boot:run
```

- ***Credentials*** — one user, `admin`/`admin`, role `ACTUATOR`, from `spring.security.user`. Override both with
  environment variables:

```bash
ACTUATOR_USER=ops ACTUATOR_PASSWORD=s3cret mvn -pl product-service spring-boot:run
```

- The same values are reused for the Eureka `defaultZone` URL and the SBA metadata, so ***eureka-server, admin-server
  and this service must agree*** on them.

**Direct calls:**

```bash
export CURL_CA_BUNDLE=certs/out/ca.crt   # dev CA: registry, order, product serve HTTPS (root README §9)
curl -u admin:admin https://localhost:8083/api/products
curl -u admin:admin https://localhost:8083/api/products/202
curl -i -u admin:admin https://localhost:8083/api/products/999   # 404
curl -i https://localhost:8083/api/products                       # 401 + WWW-Authenticate: Basic
curl https://localhost:8083/actuator/health                       # public
curl -u admin:admin https://localhost:8083/actuator/quartz        # secured
```

**Via the gateway** (`:8080`, which forwards the `Authorization` header downstream):

```bash
curl -u admin:admin http://localhost:8080/api/products
curl -u admin:admin http://localhost:8080/api/products/201
```

- ***Port 8083 clash*** — `8083` is also the default REST port of ***Kafka Connect***, and a Kafka Connect container has
  been seen holding it locally. Symptom: `Web server failed to start. Port 8083 was already in use.` Either stop the
  container or move this service:

```bash
docker ps --filter publish=8083            # find the culprit
docker stop <container>
# or run product-service elsewhere — Eureka/the gateway pick up the new port automatically
mvn -pl product-service spring-boot:run -Dspring-boot.run.arguments=--server.port=8093
SERVER_PORT=8093 mvn -pl product-service spring-boot:run
```

<a id="eureka-registration"></a>

<a id="3--eureka-registration"></a>
## <span style="color:hsl(66,80%,50%)">3. 📇 <a name="h-03-eureka-registration"><img src="images/icons/heading/README/03-eureka-registration.svg" height="36" align="middle" alt="Eureka registration"></a></span>

```yaml
eureka:
  server:
    instances: [ localhost:8761, 127.0.0.1:8762, 127.0.0.2:8763 ]   # registry nodes, same list in every module
  client:
    service-url:
      defaultZone: http://${…}@${eureka.server.instances[0]}/eureka/,http://${…}@${eureka.server.instances[1]}/eureka/,http://${…}@${eureka.server.instances[2]}/eureka/
  instance:
    lease-renewal-interval-in-seconds: 10      # heartbeat every 10 s (default 30)
    lease-expiration-duration-in-seconds: 30   # (default 90)
    prefer-ip-address: true
    metadata-map:
      user.name: ${spring.security.user.name}
      user.password: ${spring.security.user.password}
```

- ***Credentialed `defaultZone`*** — `eureka-server` is itself behind Basic auth, so the client embeds `user:password@`
  in the URL; the Eureka client turns the userinfo into a Basic `Authorization` header on register/renew/fetch calls.
- ***`prefer-ip-address: true`*** — the instance registers its IP instead of the machine hostname, so
  `lb://PRODUCT-SERVICE` in the gateway and SBA's polling resolve to an address that works even when the hostname does
  not resolve (containers, VPNs).
- ***`metadata-map` credentials for SBA*** — `admin-server` discovers this instance through Eureka and reads
  `user.name` / `user.password` from its metadata to call the secured `/actuator/**` endpoints. Without them SBA shows
  the instance but every view except health/info fails with `401`.
- ***Application name*** — `spring.application.name: product-service` becomes the Eureka app ID `PRODUCT-SERVICE`.
- ***Tests switch Eureka off*** — [application-test.yml](src/test/resources/application-test.yml) sets
  `eureka.client.enabled: false`.

<a id="security-in-detail"></a>

<a id="4--security-in-detail"></a>
## <span style="color:hsl(339,80%,58%)">4. 🔐 <a name="h-04-security-in-detail"><img src="images/icons/heading/README/04-security-in-detail.svg" height="36" align="middle" alt="Security in detail"></a></span>

All of it is one bean in [SecurityConfig.java](src/main/java/com/learning/discovery/product/config/SecurityConfig.java):

```java

@Bean
SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
    return http
            .authorizeHttpRequests(auth -> auth
                    .requestMatchers("/actuator/health/**", "/actuator/info",
                            "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**", "/error").permitAll()
                    .anyRequest().authenticated())
            .httpBasic(Customizer.withDefaults())
            .csrf(csrf -> csrf.ignoringRequestMatchers("/api/**", "/actuator/**"))
            .build();
}
```

- ***HTTP Basic only*** — no form login, no sessions to speak of; an unauthenticated request gets `401` with
  `WWW-Authenticate: Basic`.
- ***User store*** — Boot's auto-configured `InMemoryUserDetailsManager` built from `spring.security.user` (`admin`/
  `admin`, role `ACTUATOR`). Any authenticated user may call anything; there is ***no role-based authorization***.

| Path                                                    | Access        | Why                                                |
|---------------------------------------------------------|---------------|----------------------------------------------------|
| `/actuator/health/**` (also matches `/actuator/health`) | public        | Liveness/readiness probes, Eureka/SBA status       |
| `/actuator/info`                                        | public        | SBA instance info                                  |
| `/swagger-ui.html`, `/swagger-ui/**`, `/v3/api-docs/**` | public        | Browse the API docs without logging in             |
| `/error`                                                | public        | So a `404`/`500` error body is not masked as `401` |
| everything else (`/api/**`, other `/actuator/**`)       | authenticated | Basic auth                                         |

- ***CSRF rules*** — CSRF stays on by default but is ***ignored for `/api/**` and `/actuator/**`***, so stateless
  Basic-auth clients (curl, SBA, the gateway) can send `POST` to `/actuator/shutdown`, `/actuator/restart`,
  `/actuator/refresh`, `/actuator/env`, `/actuator/loggers/*` and `/actuator/jolokia` without a token. Any other unsafe
  request would still need a CSRF token.
- ***Audit events*** —
  because [ActuatorConfig.java](src/main/java/com/learning/discovery/product/config/ActuatorConfig.java) declares an
  `InMemoryAuditEventRepository`, Boot registers its Spring Security audit listeners: every Basic login produces
  `AUTHENTICATION_SUCCESS` / `AUTHENTICATION_FAILURE`, and denied access produces `AUTHORIZATION_FAILURE`, all visible
  at `/actuator/auditevents` (SBA "Audit Events"). Expect lots of `admin` successes — SBA polls continuously.

```mermaid
sequenceDiagram
    autonumber
    participant Caller as Caller (curl / gateway)
    participant Sec as product-service<br/>SecurityFilterChain
    participant Ctl as ProductController
    participant Audit as InMemoryAuditEventRepository
    participant SBA as admin-server (SBA)
    participant Eureka as eureka-server
    participant Act as product-service<br/>/actuator/**

    Caller->>Sec: GET /api/products (no Authorization)
    Sec-->>Caller: 401 WWW-Authenticate: Basic
    Caller->>Sec: GET /api/products, Authorization: Basic admin:admin
    Sec->>Audit: AUTHENTICATION_SUCCESS
    Sec->>Ctl: authenticated request
    Ctl-->>Caller: 200 [6 products]

    SBA->>Eureka: fetch registry (PRODUCT-SERVICE + metadata user.name/user.password)
    SBA->>Act: GET /actuator/health (public, no auth needed)
    Act-->>SBA: 200 {"status":"UP", details}
    SBA->>Act: GET /actuator/metrics, Basic from metadata
    Act-->>SBA: 200 metrics
    SBA->>Act: POST /actuator/loggers/{name} (CSRF ignored for /actuator/**)
    Act-->>SBA: 204
```

<a id="actuator-endpoints"></a>

<a id="5--actuator-endpoints-and-sba-views"></a>
## <span style="color:hsl(116,80%,58%)">5. 📊 <a name="h-05-actuator-endpoints-and-sba-views"><img src="images/icons/heading/README/05-actuator-endpoints-and-sba-views.svg" height="36" align="middle" alt="Actuator endpoints and SBA views"></a></span>

All 20 endpoints below are listed in `management.endpoints.web.exposure.include`. Only `health` and `info` are public;
the rest need Basic auth. The cross-module matrix is in [root §8](../README.md#security-and-sba-features).

| Endpoint        | SBA view                     | Backing config in this module                                                                                                                                                                                 |
|-----------------|------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `health`        | Details → Health             | `management.endpoint.health.show-details: always`                                                                                                                                                             |
| `info`          | Details → Info               | `info.app.*` + `management.info.*.enabled` (see below)                                                                                                                                                                        |
| `heapdump`      | Heap Dump                    | `management.endpoint.heapdump.access: unrestricted` (Boot 3.5+ defaults it to `none`, as of 2026)                                                                                                             |
| `logfile`       | Logfile                      | `logging.file.name: logs/${spring.application.name}.log` — no file, no endpoint                                                                                                                               |
| `env`           | Environment                  | exposure only; `management.endpoint.env.post.enabled: true` enables the SBA "Update" form (`POST /actuator/env`, Spring Cloud Context)                                                                        |
| `shutdown`      | Shutdown button              | `management.endpoint.shutdown.access: unrestricted`                                                                                                                                                           |
| `restart`       | Restart button               | `management.endpoint.restart.access: unrestricted` (Spring Cloud Context `RestartEndpoint`)                                                                                                                   |
| `refresh`       | Environment → Refresh        | `management.endpoint.refresh.access: unrestricted`; re-binds `@ConfigurationProperties` / `@RefreshScope` beans                                                                                               |
| `metrics`       | Details / Metrics            | Micrometer, auto-configured                                                                                                                                                                                   |
| `loggers`       | Loggers (change levels live) | auto-configured                                                                                                                                                                                               |
| `threaddump`    | Threads                      | auto-configured                                                                                                                                                                                               |
| `mappings`      | Mappings                     | auto-configured                                                                                                                                                                                               |
| `beans`         | Beans                        | auto-configured                                                                                                                                                                                               |
| `configprops`   | Configuration Properties     | auto-configured                                                                                                                                                                                               |
| `httpexchanges` | HTTP Exchanges               | `InMemoryHttpExchangeRepository` bean in [ActuatorConfig.java](src/main/java/com/learning/discovery/product/config/ActuatorConfig.java) (keeps the last 100)                                                  |
| `startup`       | Startup                      | `new BufferingApplicationStartup(2048)` set in `main()` of [ProductServiceApplication.java](src/main/java/com/learning/discovery/product/ProductServiceApplication.java) — ***only when started via `main`*** |
| `auditevents`   | Audit Events                 | `InMemoryAuditEventRepository` bean in [ActuatorConfig.java](src/main/java/com/learning/discovery/product/config/ActuatorConfig.java) + Spring Security login events                                          |
| `sbom`          | SBOM                         | root [../pom.xml](../pom.xml) `cyclonedx-maven-plugin` writes `META-INF/sbom/application.cdx.json` during the build                                                                                           |
| `quartz`        | Quartz                       | `spring-boot-starter-quartz` + `HeartbeatJob` (§6)                                                                                                                                                            |
| `jolokia`       | JMX                          | `jolokia-support-springboot` 2.6.3 (servlet-only, which is why the WebFlux gateway/admin modules lack it)                                                                                                     |

```bash
export CURL_CA_BUNDLE=certs/out/ca.crt   # dev CA: registry, order, product serve HTTPS (root README §9)
curl -u admin:admin https://localhost:8083/actuator/startup | jq '.timeline.events | length'
curl -u admin:admin https://localhost:8083/actuator/quartz/jobs/demo/heartbeatJob
curl -u admin:admin -o heap.hprof https://localhost:8083/actuator/heapdump
curl -u admin:admin -X POST -H 'Content-Type: application/json' \
     -d '{"configuredLevel":"DEBUG"}' https://localhost:8083/actuator/loggers/com.learning
curl -u admin:admin -X POST https://localhost:8083/actuator/shutdown   # stops the instance
```

### <span style="color:hsl(20,80%,58%)">Health probes, info and tags</span>

- ***Probes*** — `management.endpoint.health.probes.enabled: true` adds public `/actuator/health/liveness` and
  `/actuator/health/readiness` (SBA Details → Health groups).
- ***Info*** — `info.app.*` (name, description, `tier: backend`, environment) plus the `java`, `os`, `process`
  contributors (`management.info.*.enabled`) → SBA Details → Info.
- ***Tags*** — `eureka.instance.metadata-map.tags.environment` (`APP_ENV`, default `local`) and `tags.tier: backend` →
  badges in SBA's application list.
- Custom health indicators and metrics live in [order-service](../order-service/README.md) only.

<a id="quartz-logging-config"></a>

<a id="6--quartz-job-file-logging-and-applicationyml"></a>
## <span style="color:hsl(306,80%,58%)">6. ⏰ <a name="h-06-quartz-job-file-logging-and-application-yml"><img src="images/icons/heading/README/06-quartz-job-file-logging-and-application-yml.svg" height="36" align="middle" alt="Quartz job, file logging and application.yml"></a></span>

**Quartz demo job**

- ***[HeartbeatJob.java](src/main/java/com/learning/discovery/product/job/HeartbeatJob.java)*** — a `QuartzJobBean` that
  only logs `Heartbeat from product-service (fire time …)`.
- ***[QuartzConfig.java](src/main/java/com/learning/discovery/product/job/QuartzConfig.java)*** — `JobDetail`
  `demo.heartbeatJob` (`storeDurably()`) and `Trigger` `demo.heartbeatTrigger` with
  `SimpleScheduleBuilder.repeatMinutelyForever()`; Boot's `SchedulerFactoryBean` auto-registers both beans.
- ***In-memory job store*** — `spring.quartz.job-store-type: memory` (`RAMJobStore`): no tables, schedules vanish on
  restart, non-clustered.
- ***Purpose*** — gives SBA's Quartz view and `/actuator/quartz` something to show (jobs, triggers, next fire time); you
  can pause/resume it there.

**File logging**

- ***`logging.file.name: logs/product-service.log`*** — relative to the working directory, which is the repo root
  (IDE run configs, and `spring-boot:run` via `<workingDirectory>` in [pom.xml](pom.xml)), so it writes
  `logs/product-service.log`. Its only purpose is to
  enable `/actuator/logfile` (SBA "Logfile"); console logging is unchanged.

**Annotated [application.yml](src/main/resources/application.yml)**

```yaml
spring:
  application:
    name: product-service                       # Eureka app ID PRODUCT-SERVICE, log file name
  security:
    user:
      name: ${ACTUATOR_USER:admin}              # single Basic-auth user
      password: ${ACTUATOR_PASSWORD:admin}
      roles: ACTUATOR
  quartz:
    job-store-type: memory                      # RAMJobStore, no DB

server:
  port: 8083                                    # clashes with Kafka Connect's default

eureka:
  server:
    instances: [ localhost:8761, 127.0.0.1:8762, 127.0.0.2:8763 ]   # registry nodes, same list in every module
  client:
    service-url:
      defaultZone: http://${…}@${eureka.server.instances[0]}/eureka/,http://${…}@${eureka.server.instances[1]}/eureka/,http://${…}@${eureka.server.instances[2]}/eureka/
  instance:
    prefer-ip-address: true                     # register IP, not hostname
    metadata-map:
      user.name: ${spring.security.user.name}   # SBA uses these to call the secured actuator
      user.password: ${spring.security.user.password}

logging:
  file:
    name: logs/${spring.application.name}.log   # enables /actuator/logfile

management:
  endpoints:
    web:
      exposure:
        include: [health, info, env, metrics, loggers, threaddump, heapdump, mappings,
                  beans, configprops, logfile, shutdown, restart, refresh, httpexchanges,
                  startup, auditevents, sbom, quartz, jolokia]   # a list in the real file
  endpoint:
    shutdown: { access: unrestricted }          # SBA Shutdown button
    restart:  { access: unrestricted }          # SBA Restart button
    refresh:  { access: unrestricted }          # SBA Environment → Refresh
    env:
      post: { enabled: true }                   # SBA Environment "Update" form
    health:
      show-details: always                      # details visible even to anonymous callers
    heapdump: { access: unrestricted }          # Boot 3.5+ default is none
```

<a id="tests"></a>

<a id="7--tests"></a>
## <span style="color:hsl(184,80%,58%)">7. 🧪 <a name="h-07-tests"><img src="images/icons/heading/README/07-tests.svg" height="36" align="middle" alt="Tests"></a></span>

Both classes activate the `test` profile, so [application-test.yml](src/test/resources/application-test.yml) turns the
Eureka client off. Run with `mvn -pl product-service verify` (surefire runs `*Test`, failsafe runs `*IT`;
see [root §5](../README.md#tests)).

**[ProductControllerTest.java](src/test/java/com/learning/discovery/product/controller/ProductControllerTest.java)** —
`@WebMvcTest(ProductController.class)` + `@Import(SecurityConfig.class)` + class-level `@WithMockUser`, using `MockMvc`
(web slice only, no server); `ProductService` is a `@MockitoBean` stubbed with 3 products.

| Test                                      | Checks                                                                     |
|-------------------------------------------|----------------------------------------------------------------------------|
| `getProductsReturnsSeedList`              | `GET /api/products` → `200`, 3 items, first is `Keyboard`                  |
| `getProductByIdReturnsMatch`              | `GET /api/products/202` → `200`, name `Monitor`, price `199.99`            |
| `getProductsWithoutCredentialsReturns401` | `@WithAnonymousUser` → `401` (proves the real `SecurityConfig` is applied) |
| `getProductByUnknownIdReturns404ProblemDetail` | `GET /api/products/999` → `404` `application/problem+json`            |
| `nonNumericIdReturns400ProblemDetail`     | `GET /api/products/abc` → `400` `application/problem+json`                 |

**[ProductServiceApplicationIT.java](src/test/java/com/learning/discovery/product/ProductServiceApplicationIT.java)** —
`@SpringBootTest(webEnvironment = RANDOM_PORT)`, real embedded Tomcat, Testcontainers Postgres (`@ServiceConnection`,
Docker required), `RestTestClient` bound to `http://localhost:<port>`.

| Test                                        | Checks                                                                                                |
|---------------------------------------------|-------------------------------------------------------------------------------------------------------|
| `apiWithoutCredentialsReturns401`           | `GET /api/products` without auth → `401`                                                              |
| `fullStackReturnsFlywaySeededProductsOverHttp` | Basic `admin`/`admin` → `2xx`, 6 items                                                             |
| `productByIdKeepsNumericPriceScale`         | `GET /api/products/201` → `Keyboard`, price `49.99`                                                   |
| `unknownProductReturns404`                  | `GET /api/products/999` → `404`                                                                       |
| `readinessIncludesDatabase`                 | `GET /actuator/health/readiness` → `UP`                                                               |
| `healthEndpointIsPublicAndReportsUp`        | `GET /actuator/health` without auth → `2xx`, `status = UP`                                            |
| `secureActuatorEndpointsRequireCredentials` | `GET /actuator/quartz` → `401` without auth, `200` with it (also proves the Quartz endpoint is wired) |
| `openApiSpecIsPublicAndDeclaresBasicAuth`   | `/v3/api-docs` → `basicAuth` scheme, server URL `/`, documented 404 on `/api/products/{id}`           |
| `swaggerUiIsPublic`                         | `/swagger-ui.html` → `2xx`                                                                            |

<a id="gotchas"></a>

<a id="8--gotchas"></a>
## <span style="color:hsl(45,80%,58%)">8. ⚠️ <a name="h-08-gotchas"><img src="images/icons/heading/README/08-gotchas.svg" height="36" align="middle" alt="Gotchas"></a></span>

- ***Port 8083 vs Kafka Connect*** — see [§2](#run-and-credentials); stop the container or override `server.port`.
- ***`/actuator/startup` only exists when launched via `main()`*** — `@SpringBootTest` does not call `main`, so there is
  no `BufferingApplicationStartup` and the endpoint is absent in tests. The buffer holds 2048 steps; later steps are
  dropped.
- ***Package-private `static void main`*** — `ProductServiceApplication` uses the Java 25 (JEP 512) instance-main launch
  protocol; on older JDKs the class has no runnable entry point.
- ***Credentials must match across modules*** — changing `ACTUATOR_USER`/`ACTUATOR_PASSWORD` here only works if
  `eureka-server` accepts them (otherwise registration fails with `401`) and SBA reads them from metadata. The IT
  hard-codes `admin`/`admin`, so exporting different values in your shell breaks it.
- ***Mutating endpoints are wide open to any authenticated user*** — `shutdown`, `restart`, `env` POST, `refresh`,
  `loggers` POST and `jolokia` can stop or reconfigure the JVM; CSRF is disabled for them. Acceptable for a local demo,
  never on a public port.
- ***`show-details: always` on a public endpoint*** — anonymous callers see health component details (disk space, ping,
  etc.).
- ***Heap dumps are large and contain secrets*** — including the plaintext Basic password held in memory.
- ***`/actuator/sbom` needs a Maven build*** — the CycloneDX file is generated at build time; running from an IDE
  without a Maven build leaves the endpoint empty/404.
- ***Quartz state is in-memory*** — pausing the job in SBA does not survive a restart.
- ***`logs/` is relative to the working directory*** — launched from elsewhere (e.g. an IDE with the repo root as CWD),
  the log lands in a different `logs/` folder.
- ***`spring-cloud-starter-loadbalancer` is unused here*** — the module never calls another service; only
  `order-service` does.
- ***Shutdown deregisters cleanly, a kill does not*** — `POST /actuator/shutdown` closes the context and the Eureka
  client cancels its lease; a `kill -9` leaves `PRODUCT-SERVICE` in the registry until the lease expires (~60–90 s
  here: 2 × the 30 s lease plus up to one 30 s eviction sweep), and the gateway may route to a dead instance meanwhile.

<a id="qa"></a>

<a id="9--qa"></a>
## <span style="color:hsl(0,80%,58%)">9. ❓ <a name="h-09-q-a"><img src="images/icons/heading/README/09-q-a.svg" height="36" align="middle" alt="Q&amp;A"></a></span>

<a id="qa-sba-call-options"></a>

**Q1. What are the different ways Spring Boot Admin can call `product-service`, and what does `product-service` need for each?**

- ***SBA always pulls.*** admin-server polls `/actuator/health` (every 10 s), reads `/actuator/info`, and proxies every
  UI view through itself (`/instances/{id}/actuator/**`), so the browser never calls `product-service` directly.
- ***Two choices vary:*** how SBA *learns* the actuator URL (A) and how it *authenticates* the call (B).

***A. How SBA finds `product-service`***

| # | Way                                       | Who knows the URL                     | Used here |
|---|-------------------------------------------|---------------------------------------|-----------|
| 1 | Eureka discovery                          | Eureka registry, read by admin-server | **yes**   |
| 2 | SBA client (push)                         | `product-service` registers itself with SBA   | no        |
| 3 | Static list (`SimpleDiscoveryClient`)     | admin-server's `application.yml`      | no        |
| 4 | Kubernetes discovery                      | Kubernetes API (Services/Endpoints)   | no        |

**A1. Eureka discovery (current setup).** No SBA dependency in `product-service`; SBA turns each Eureka instance into an SBA
instance.

```yaml
# product-service/src/main/resources/application.yml
eureka:
  client:
    service-url:
      defaultZone: http://admin:admin@localhost:8761/eureka/,http://admin:admin@127.0.0.1:8762/eureka/,http://admin:admin@127.0.0.2:8763/eureka/
  instance:
    prefer-ip-address: true            # SBA calls the address registered here, it must be reachable
    metadata-map:
      user.name: ${spring.security.user.name}         # Basic credentials SBA sends (see B1)
      user.password: ${spring.security.user.password}
      tags.tier: backend                              # badge in SBA
management:
  endpoints:
    web:
      exposure:
        include: health, info, env, metrics, loggers  # ... whatever SBA views you want
```

Extra metadata SBA reads when actuator isn't on the defaults:

| Metadata key              | Set it when                                                                                           |
|---------------------------|-------------------------------------------------------------------------------------------------------|
| `management.port`         | actuator runs on its own `management.server.port` (Spring Cloud Netflix adds this one automatically)  |
| `management.context-path` | actuator isn't under `/actuator` (`management.endpoints.web.base-path`)                               |
| `management.address`      | actuator listens on a different host/IP than the app                                                  |
| `management.scheme`       | actuator uses another scheme than the app (e.g. `https`)                                              |
| `health.path`             | health isn't at `<context-path>/health`                                                               |

**A2. SBA client (push).** `product-service` POSTs its own URLs to admin-server at startup and DELETEs on shutdown. Useful
without a registry.

```xml
<dependency>
    <groupId>de.codecentric</groupId>
    <artifactId>spring-boot-admin-starter-client</artifactId>
</dependency>
```

```yaml
spring:
  boot:
    admin:
      client:
        url: https://localhost:8084               # where admin-server is (HTTPS)
        username: ${ACTUATOR_USER:admin}          # credentials FOR admin-server (POST /instances)
        password: ${ACTUATOR_PASSWORD:admin}
        instance:
          prefer-ip: true                         # register the IP instead of the hostname
          # service-base-url: http://product-service.example:8083   # override when the auto-detected URL is unreachable (NAT, containers)
          metadata:
            user.name: ${spring.security.user.name}       # credentials SBA sends BACK to product-service's actuator
            user.password: ${spring.security.user.password}
```

- admin-server must permit `POST /instances` with Basic and exclude it from CSRF.
- Don't combine with A1: the same app shows up twice (one entry per source).

**A3. Static list on admin-server.** `product-service` needs nothing SBA-specific, only exposed and secured actuator; its URL
and credentials live in admin-server's config:

```yaml
# admin-server/src/main/resources/application.yml
spring:
  cloud:
    discovery:
      client:
        simple:
          instances:
            product-service:
              - uri: https://localhost:8083
                metadata:
                  user.name: admin
                  user.password: admin
```

- No health-based registration: a stopped instance stays listed as `OFFLINE` until you edit the list.

**A4. Kubernetes.** admin-server uses `spring-cloud-starter-kubernetes-client` instead of Eureka. `product-service` needs a
Kubernetes `Service`; name a separate actuator port `management` in the Service's ports, and put `user.name` /
`tags.*` style keys in the Service's labels/annotations (Spring Cloud Kubernetes copies them into the instance metadata).

***B. How SBA authenticates to `product-service`'s actuator***

| #  | Method                     | `product-service` side                                                                      | admin-server side                                                                                                                                   |
|----|----------------------------|-------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------|
| B1 | Basic, per-instance        | `httpBasic()` on actuator + metadata `user.name` / `user.password` (**used here**)  | `spring.boot.admin.instance-auth.enabled: true` (default)                                                                                           |
| B2 | Basic, per-service         | `httpBasic()` only, no credentials in metadata                                      | `spring.boot.admin.instance-auth.service-map.<registered-name>.user-name` / `.user-password`                                                        |
| B3 | Basic, one shared login    | `httpBasic()` only                                                                  | `spring.boot.admin.instance-auth.default-user-name` / `.default-password`                                                                           |
| B4 | OAuth2 bearer token        | `spring-boot-starter-oauth2-resource-server`, actuator requires e.g. `SCOPE_actuator` | `client_credentials` client + `InstanceExchangeFilterFunction`, see [admin-server Q7](../admin-server/README.md#qa-basic-ui-oauth-backend)           |
| B5 | Custom header / API key    | a filter that checks e.g. `X-Api-Key` on `/actuator/**`                             | a `ReactiveHttpHeadersProvider` (or `HttpHeadersProvider`) bean returning that header                                                               |
| B6 | mutual TLS (**used here too**, on top of B1) | `server.ssl.client-auth: want` + `ClientCertificateSubjectFilter` allow-listing `CN=admin-server`; registered https | `spring.http.clients.ssl.bundle` with a key store (admin-server's `service-identity` bundle) |
| B7 | network only (no auth)     | `permitAll()` on `/actuator/**`, ideally on an internal-only `management.server.port` | nothing                                                                                                                                      |

- ***B1–B3 are tried in that order*** — SBA's `BasicAuthHttpHeaderProvider` uses metadata first, then `service-map`,
  then the default credentials. Metadata also accepts `user-name` / `user-password` or `username` / `userpassword`.
- ***Credentials in metadata are visible*** to anyone who can read the Eureka registry (`/eureka/apps`); B2/B3 keep
  them only on admin-server, B4 removes shared passwords entirely.
- ***POSTs need CSRF off for actuator*** — SBA's Environment update, Refresh, Restart and Shutdown send no CSRF token,
  hence `csrf.ignoringRequestMatchers("/actuator/**")` in this module's `SecurityConfig`.
- ***Public paths*** — `/actuator/health/**` and `/actuator/info` are `permitAll()` here, so status still shows even
  with wrong credentials; the other views then fail with `401`.

<a id="qa-money-bigdecimal-pitfalls"></a>

**Q2. 🔥 Prices are `BigDecimal` in Java and `NUMERIC(10,2)` in Postgres. Where can money still go wrong between the
database and a browser?**

- ***`BigDecimal` is exact only while the value stays in Java.*** There are three places it stops being exact or
  complete: the schema, `equals`, and the JSON boundary.
- ***No currency*** — `Product(Long id, String name, BigDecimal price)` says `49.99` but not *what*. Adding currencies
  later breaks `NUMERIC(10,2)` too: JPY has 0 decimal places, BHD has 3. Money is `(amount, currency)`, with the
  scale set per currency.
- ***Silent rounding and overflow in Postgres*** — a value with more decimals is ***rounded*** to the column's scale
  (`19.999` → `20.00`) without any error. Anything ≥ 100,000,000 fails with "numeric field overflow", which surfaces
  as a 500 from `ApiExceptionHandler`'s catch-all, not a 400.
- ***`equals` vs `compareTo`*** — `new BigDecimal("999.00").equals(new BigDecimal("999.0"))` is ***false*** (scale
  differs). `Product` is a record, so its generated `equals` inherits this. Two products with the same price can be
  unequal in tests, `Set`s and cache keys. Use `compareTo` (or `stripTrailingZeros`) when comparing amounts.
- ***JSON → JavaScript*** — Jackson writes `49.99` as a JSON ***number***, and `JSON.parse` turns it into an IEEE-754
  double. Display is fine, but arithmetic in the browser (cart totals, discounts) drifts: `0.1 + 0.2 !== 0.3`.

| Wire format                         | Pros                                     | Cons                                        |
|-------------------------------------|------------------------------------------|---------------------------------------------|
| JSON number `49.99` (today)         | natural, what OpenAPI shows              | clients parse to double                     |
| String `"49.99"` (`@JsonFormat(shape = STRING)`) | exact in every language        | clients must parse it into a decimal type   |
| Integer minor units `4999` + `"EUR"` | exact, easy to sum                      | everyone must know the currency's scale     |

- ***Creating values*** — `new BigDecimal(0.1)` captures the double's binary error. Use `new BigDecimal("0.1")` or
  `BigDecimal.valueOf(0.1)`.
- ***Arithmetic*** — tax and discounts need an explicit `RoundingMode` (often `HALF_EVEN`) and an agreed point at which
  you round (per line or per total). An unbounded `divide` throws `ArithmeticException` on non-terminating results.
- ***Interview point*** — price ***calculation*** belongs on the server. Clients get pre-computed totals as strings or
  minor units and never do money arithmetic.

<a id="qa-http-caching-basic-auth"></a>

**Q3. 🔥 The catalogue is identical for every caller and read far more than it changes. Why does nothing cache it
today, and where would you cache it, given Basic auth on `/api/**`?**

- ***Two defaults turn caching off: Spring Security's headers and the HTTP rule for authenticated requests.***
  - ***Spring Security adds `Cache-Control: no-cache, no-store, max-age=0, must-revalidate`*** (plus `Pragma` and
    `Expires: 0`) to every response by default, so even the browser re-fetches. It steps back if the application
    sets its own cache headers.
  - ***RFC 9111*** — a ***shared*** cache (CDN, reverse proxy) must not reuse a response to a request that carried
    `Authorization` unless the response explicitly allows it (`public`, `s-maxage`, or `must-revalidate`). Every
    call here carries Basic credentials.
- ***Decide first: is the catalogue public data?*** If a shared cache serves it to anyone, the 401 on `/api/products`
  protects nothing. Either add `/api/products/**` to `app.security.public-paths` and cache freely, or keep it private
  and cache only per client.
- ***Where to cache***:

| Layer                         | How                                                                                     | Saves                    | Catch                                                                                                 |
|-------------------------------|-----------------------------------------------------------------------------------------|--------------------------|-------------------------------------------------------------------------------------------------------|
| Browser / client              | `Cache-Control: private, max-age=60` from the controller                                | round-trips              | per client only; stale for up to `max-age`                                                            |
| Conditional requests          | `ETag` + `If-None-Match` → `304`                                                        | bandwidth                | `ShallowEtagHeaderFilter` hashes the ***rendered*** body, so the DB query still runs; a cheap "deep" ETag needs a version or `updated_at` column (this table has none) |
| CDN / shared proxy            | `Cache-Control: public, s-maxage=300`                                                   | origin load, latency     | only for public data; purge on change                                                                 |
| In-process (Caffeine)         | `@Cacheable`, as in [order-service §4](../order-service/README.md#caching)              | DB reads                 | one cache per instance; invalidation across instances ([order-service Q5](../order-service/README.md#qa-create-order-design)) |

- ***This service, as is*** — 6 rows, read-only, changes only through Flyway. The cheapest big win is
  `Cache-Control` from the controller (`ResponseEntity.ok().cacheControl(CacheControl.maxAge(...))`) plus an in-process
  cache invalidated at startup. A deploy is the only way data changes today.
- ***Once prices change at runtime*** — a short TTL bounds how stale a price can be. Remember that the price a client
  saw in a cached page must not be the price you charge ([Q6](#qa-order-product-reference)).

<a id="qa-jolokia-attack-surface"></a>

**Q4. 🔥 `/actuator/jolokia` is exposed, with CSRF off for `/actuator/**`. What can a caller with the credentials
actually do to the JVM, and how do you lock it down?**

- ***Jolokia is a JSON-over-HTTP bridge to JMX.*** It can read and write any MBean attribute and ***invoke any
  operation*** on the platform MBean server (`POST /actuator/jolokia` with `{"type":"exec", ...}`). It powers SBA's
  JMX view, and it reaches much further than the `heapdump`/`shutdown` endpoints the
  [Gotchas](#gotchas) already flag.
- ***What is reachable here*** — mostly JDK platform MBeans. Boot keeps its own JMX export off by default
  (`spring.jmx.enabled` is false), so Spring beans, Hikari and Tomcat MBeans don't appear unless you turn them on:

| MBean                                    | Abuse                                                                                         |
|------------------------------------------|-----------------------------------------------------------------------------------------------|
| `com.sun.management:type=HotSpotDiagnostic` | `dumpHeap` to ***any path the process can write*** (fill the disk, drop secrets somewhere readable); `setVMOption` on manageable flags |
| `com.sun.management:type=DiagnosticCommand` | `jcmd` operations over HTTP: system properties (secrets passed as `-D`), VM flags, thread dumps; newer JDKs can also load agents, which means code execution if the attacker can place a file |
| `java.lang:type=Memory`, `Threading`     | force GCs in a loop, enable expensive CPU-time tracking: cheap denial of service              |
| Logback `JMXConfigurator` (only if `<jmxConfigurator/>` is in the logback config) | `reloadByURL` loads attacker-controlled config. This was the classic actuator-to-RCE chain in public write-ups |

- ***Why CSRF matters here*** — Jolokia also accepts GET requests (`/actuator/jolokia/exec/...`), and the
  `/actuator/**` CSRF exemption removes the token check for POSTs. Only the Basic credentials stand in the way, and
  every module shares them (root [FAQ 12.10](../README.md#faq-shared-credentials-blast-radius)).
- ***History*** — Jolokia has had its own CVEs (e.g. a JNDI injection in proxy mode in older 1.x releases). Keep it
  patched (2.6.3 here, from `learning-bom`), and keep proxy mode off.
- ***Lock down, in order of strength***:
  1. ***Don't expose it in prod*** — drop `jolokia` from `exposure.include`. Micrometer metrics cover the "read a
     number" use case without arbitrary `exec`.
  2. ***Restrictor policy*** — a Jolokia access policy (`jolokia-access.xml`) that allows `read` on a short list of
     MBeans and denies `exec`/`write`. See the `jolokia-support-springboot` docs for how to point at it.
  3. ***Separate management plane*** — `management.server.port` on an internal interface, with its own
     credentials and an admin role, not the API user.
- ***Detect*** — audit events show who authenticated. Also alert on any `exec` request in the access log, and on
  `.hprof` files appearing outside the expected directory.

<a id="qa-zero-downtime-schema-change"></a>

**Q5. 🔥🔥 Add a `currency` column and rename `name` to `title` while 2 instances keep serving. Design the Flyway
migrations for zero downtime and rollback.**

***Expand → migrate → contract, spread over separate releases, so the schema always works for both the old and the
new code that run side by side during a rolling deploy.*** Never ship a destructive migration in the same release as
the code that stops using the column.

- ***How Flyway behaves here*** — each instance runs `db/migration` at startup:
  - ***Concurrent starts are serialised*** — Flyway takes a lock (an advisory lock on PostgreSQL), so the second
    instance waits, then finds the migration already applied.
  - ***Postgres DDL is transactional*** — a failed script rolls back completely, with no half-applied schema.
    Exception: statements like `CREATE INDEX CONCURRENTLY` can't run in a transaction and need Flyway's per-script
    non-transactional option.
  - ***Checksums*** — editing `V2__seed_products.sql` after it ran makes validation fail, so ***every new instance
    refuses to start*** while the old ones keep serving. Never edit applied migrations; add `V3`.
- ***Release plan***:

| Release | Migration                                                                                     | Code                                                       | Old code still works? |
|---------|-----------------------------------------------------------------------------------------------|------------------------------------------------------------|-----------------------|
| N       | `V3`: `ADD COLUMN currency CHAR(3) NOT NULL DEFAULT 'EUR'`, `ADD COLUMN title VARCHAR(100)`, backfill `title = name` | unchanged (record still maps `name`)                      | yes: Spring Data JDBC selects explicit columns, so extra columns are ignored |
| N+1     | none (or a trigger keeping `name`/`title` in sync if anything writes)                         | `Product(id, title, price, currency)`; API keeps `name` as a deprecated alias | yes: `name` is still there |
| N+2     | `V4`: `title SET NOT NULL`, drop `name`, after the rollback window closes                      | alias removed once clients have migrated                   | N+1 code only        |

- ***Locks are the real outage risk*** — `ADD COLUMN … DEFAULT <constant>` is metadata-only on modern Postgres, but
  it still needs a brief `ACCESS EXCLUSIVE` lock. If a long query holds the table, the `ALTER` waits, and ***every
  query queues behind the `ALTER`***. Start the script with `SET lock_timeout = '3s'` and retry the deploy rather
  than stall traffic. Backfill large tables in batches, not in one `UPDATE`.
- ***Rollback*** — Flyway Community has no undo. Rollback means ***redeploying the previous code against the expanded
  schema***, which works by construction for N and N+1. N+2 is the only point of no return; take a backup or
  snapshot first.
- ***Also fix the seed*** — `V2__seed_products.sql` puts demo rows into every environment. Move seed data to a
  location only dev/test load (for example, an extra entry in `spring.flyway.locations` per profile).
- ***Startup migrations vs a migration job*** — with many replicas or slow migrations, run Flyway once as a pre-deploy
  job and turn it off in the app (`spring.flyway.enabled: false`). Otherwise a startup probe can kill an instance
  mid-migration. The trade-off: a separate deployable and ordering in the pipeline.
- ***API contract*** — the JSON field rename is a breaking change for `gateway` clients and any consumer. Version it,
  or keep both fields during N+1 (see the tolerant-reader point in
  [user-service Q2](../user-service/README.md#qa-contract-drift-usersummary)).

<a id="qa-order-product-reference"></a>

**Q6. 🔥🔥 Orders store the product as free text (`'Keyboard'`) with no id and no price. Redesign how `order-service`
references `product-service` data.**

***Store both a stable reference (`product_id`) and an immutable snapshot of what the customer agreed to (name, unit
price, currency at order time).*** The reference is for joins and analytics. The snapshot is the legal record.

- ***What's wrong today*** (`orders.product VARCHAR(100)` vs `products(id 201–206, name, price)`, two separate
  Postgres databases):
  - ***Rename breaks the link*** — `Keyboard` → `Mechanical Keyboard` orphans every old order. Two products with the
    same name are ambiguous.
  - ***No price on the order*** — totals have to be looked up from the ***current*** catalogue, so a price change
    rewrites history.
  - ***No foreign key is possible*** across service databases. Integrity is the application's job.
- ***Target order line***: `product_id BIGINT NOT NULL, product_name VARCHAR(100), unit_price NUMERIC(…), currency
  CHAR(3), quantity INT` — the snapshot columns are written once and never updated.
- ***Getting the price at checkout***:

| Approach                                   | Consistency                                       | Availability / coupling                                    |
|--------------------------------------------|---------------------------------------------------|------------------------------------------------------------|
| Sync call to `product-service` on create   | price is current at commit time                   | orders depend on products being up (same trade-off as [order-service Q5](../order-service/README.md#qa-create-order-design)) |
| Local catalogue replica fed by `ProductChanged` events | eventually consistent (seconds)       | independent; needs event infrastructure and replay         |
| ***Price quote***: client gets a signed or stored quote (`quoteId`, price, expiry) and submits it | exact price shown = price charged; `409` if expired | one extra step; quotes must be tamper-proof          |

- ***Price changed between viewing and paying*** — with quotes this is explicit: accept the quoted price until it
  expires, then return `409 price changed`. Without quotes, the customer pays a price they never saw, or a cached
  catalogue page ([Q3](#qa-http-caching-basic-auth)) shows a price you no longer honour.
- ***Catalogue rules that make references safe*** — never reuse product ids, soft-delete (`discontinued`) instead of
  deleting, and keep the price history (`valid_from`) if finance needs "price at time T" without the snapshot.
- ***Migrating existing orders*** — a one-off job maps names to ids through `product-service`'s API (no cross-database
  join). Unmatched or ambiguous names go to a review table. The old text column becomes `product_name` (the
  snapshot).
- ***Ownership*** — `product-service` owns the catalogue. `order-service` owns its snapshot and never writes product
  data back. No shared database "to make joins easy".
- ***Monitor*** — orders whose `product_id` is unknown to `product-service`, quote expiry and `409` rates, and replica
  lag if you use events.
