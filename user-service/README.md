# <span style="color:hsl(201,80%,58%)">user-service</span>

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🧩 [Overview and REST API](#overview)
2. 🚀 [Run it](#run-and-credentials)
3. 🔎 [How other services find it](#eureka-registration)
4. 🔐 [Security](#security)
5. 📊 [Operations](#actuator-endpoints)
6. 🧪 [Tests](#tests)
7. ⚠️ [Gotchas](#gotchas)
8. ❓ [Q&A](#qa)
    - 8.1 [What are the different ways Spring Boot Admin can call `user-service`, and what does `user-service` need for each?](#qa-sba-call-options)
    - 8.2 🔥 [`order-service` maps this API onto its own `UserSummary(id, name, email)` record — what happens when `user-service` adds, renames or retypes a field, and how do you catch it before production?](#qa-contract-drift-usersummary)
    - 8.3 🔥 [Add `POST /api/users` on top of `email … UNIQUE` — why do case, a check-then-insert race and the current `id` column each break it, and what should the API return?](#qa-email-uniqueness-create)
    - 8.4 🔥 [Any authenticated caller can read any user by a sequential id — what is this vulnerability called, why can't the gateway fix it, and how do you fix it in this service?](#qa-object-level-authorization)
    - 8.5 🔥🔥 [Reads on `user-service` grow 20× — do you add Postgres read replicas, and if so how do you route reads, keep read-your-writes and survive a failover?](#qa-read-replicas-routing)
    - 8.6 🔥🔥 [A user asks to be erased (GDPR) — design deletion across `user-service`, `order-service`, logs, traces and backups](#qa-gdpr-erasure-design)

Serves users from its own Postgres, on port 8081. It is the plainest of the services, which makes it a good place to
start reading: a controller, a service, a repository, and the configuration every service here needs. It calls nobody,
but two others call it: the gateway, and `order-service` when it wants to know who placed an order.

What all services share (registry, passwords, certificates, build) is in the [root README](../README.md).

<a id="overview"></a>

## <span style="color:hsl(288,80%,58%)">1. 🧩 <a name="h-01-overview-and-rest-api"><img src="images/icons/heading/README/01-overview-and-rest-api.svg" height="36" align="middle" alt="Overview and REST API"></a></span>

<img src="images/tables/README/overview-and-rest-api.webp" width="700" alt="Table: Overview and REST API (GET /api/users, GET /api/users/{id})">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Overview and REST API -->
| Request                | Returns                                                                                              |
|------------------------|------------------------------------------------------------------------------------------------------|
| `GET /api/users`       | all users                                                                                            |
| `GET /api/users/{id}`  | one user; `404` if the id is unknown, `400` if it isn't a number                                     |

</details>

Both need the login. Errors come back as `application/problem+json`, written by
[`ApiExceptionHandler`](src/main/java/com/learning/discovery/user/controller/ApiExceptionHandler.java). The API can be
tried in [Swagger UI](https://localhost:8081/swagger-ui.html).

A request passes through three small classes:
[`UserController`](src/main/java/com/learning/discovery/user/controller/UserController.java) →
[`UserService`](src/main/java/com/learning/discovery/user/service/UserService.java) →
[`UserRepository`](src/main/java/com/learning/discovery/user/repository/UserRepository.java). The repository is a
Spring Data JDBC interface without any code. It maps rows of the table `users` to a record:

```java
@Table("users")
public record User(@Id Long id, String name, String email) {}
```

There is no way to add or change a user. Flyway inserts these five:

<img src="images/tables/README/there-is-no-way-to-add-or-change-a-user-flyway-ins.webp" width="700" alt="Table: The five users that Flyway inserts (1, 2, 3, 4, 5)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: The five users that Flyway inserts -->
| id | name  | email             |
|----|-------|-------------------|
| 1  | Alice | alice@example.com |
| 2  | Bob   | bob@example.com   |
| 3  | Carol | carol@example.com |
| 4  | Dave  | dave@example.com  |
| 5  | Erin  | erin@example.com  |

</details>

<details><summary>Dependencies (as of 2026)</summary>

<img src="images/tables/README/for-dependency-in-pom-xml.webp" width="700" alt="Table: For, Dependency in pom.xml (web, registry, database, login, operations, tests)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| For             | Dependency in [pom.xml](pom.xml)                                                                                       |
|-----------------|--------------------------------------------------------------------------------------------------------------------------|
| web             | `spring-boot-starter-webmvc`, `springdoc-openapi-starter-webmvc-ui`                                                      |
| registry        | `spring-cloud-starter-netflix-eureka-client`                                                                             |
| database        | `spring-boot-starter-data-jdbc`, `spring-boot-starter-flyway`, `flyway-database-postgresql`, `postgresql`, `spring-boot-docker-compose` (optional) |
| login           | `spring-boot-starter-security`                                                                                           |
| operations      | `spring-boot-starter-actuator`, `spring-boot-starter-quartz`, `spring-boot-starter-opentelemetry`, `jolokia-support-springboot` |
| tests           | `spring-boot-starter-webmvc-test`, `spring-boot-starter-security-test`, `spring-boot-testcontainers`, `testcontainers-postgresql` |

</details>

Spring Boot 4.1.2 and Spring Cloud 2025.1.4; all versions [come from the parent](../README.md#parent--bom-chain).

</details>

<a id="run-and-credentials"></a>

## <span style="color:hsl(66,80%,50%)">2. 🚀 <a name="h-02-run-it"><img src="images/icons/heading/README/02-run-it.svg" height="36" align="middle" alt="Run it"></a></span>

Docker must be running, and [the registry should be up](../README.md#run-order). Then, from the repo root:

```bash
mvn -pl user-service spring-boot:run

export CURL_CA_BUNDLE=certs/out/ca.crt
curl -u admin:admin https://localhost:8081/api/users/2
curl -u admin:admin -i https://localhost:8081/api/users/999            # 404
curl -i https://localhost:8081/api/users                               # 401, no login
curl https://localhost:8081/actuator/health                            # public

curl -u admin:admin http://localhost:8080/api/users                    # through the gateway
curl -u admin:admin https://localhost:8082/api/orders/101/with-user    # through order-service
```

### The database starts by itself

At startup, `spring-boot-docker-compose` runs [docker-compose.postgres.yml](../docker-compose.postgres.yml) and connects to the Postgres
in it, on `localhost:5432` (schema `user_service`). Flyway then creates the table and inserts the rows above
([migrations](src/main/resources/db/migration/)). With `java -jar`, start the container yourself; the
[order-service README](../order-service/README.md#run) explains the details, which are the same here.

<a id="eureka-registration"></a>

## <span style="color:hsl(25,80%,58%)">3. 🔎 <a name="h-03-how-other-services-find-it"><img src="images/icons/heading/README/03-how-other-services-find-it.svg" height="36" align="middle" alt="How other services find it"></a></span>

At startup the service registers as `USER-SERVICE`, from `spring.application.name`. This part of `application.yml`
decides what others learn about it:

```yaml
eureka:
  instance:
    lease-renewal-interval-in-seconds: 10       # "I am alive", every 10 s
    lease-expiration-duration-in-seconds: 30
    prefer-ip-address: true                     # register an address, not a host name
    ip-address: ${EUREKA_INSTANCE_IP:127.0.0.1}
    secure-port-enabled: true                   # callers must use https
    non-secure-port-enabled: false
    metadata-map:
      "[user.name]": ${spring.security.user.name}
      "[user.password]": ${spring.security.user.password}
      weight: ${INSTANCE_WEIGHT:1}
```

- **The address must be in the certificate.** Callers build `https://127.0.0.1:8081` from this entry and check it
  against the certificate, which lists `127.0.0.1` but not your LAN address.
- **The metadata is for others to read.** Spring Boot Admin takes the login from it, and the gateway the
  [weight](../gateway-service/README.md#lb-strategies).

The brackets in `"[user.name]"` keep the dot as part of the key. The other modules write plain `user.name:`, which
gives the same result here, because the map holds only strings.

### A second instance

```bash
mvn -pl user-service spring-boot:run -Dspring-boot.run.arguments=--server.port=8091
```

It registers under the same name, so callers now have two instances to choose from. The
[root README](../README.md#load-balancing) shows how the gateway spreads the requests, and how to check it. Give the
callers up to a minute to notice the new one.

<a id="security"></a>

## <span style="color:hsl(339,80%,58%)">4. 🔐 <a name="h-04-security"><img src="images/icons/heading/README/04-security.svg" height="36" align="middle" alt="Security"></a></span>

A request has to pass two checks: whose certificate, then whose password. The [root README](../README.md#https)
explains both; these are the rules of this service.

**Certificate:** `gateway-service`, `order-service` and `admin-server` may call. Any other certificate gets `403`. A
caller without one, such as curl, goes on to the password check.

**Password:** [SecurityConfig](src/main/java/com/learning/discovery/user/config/SecurityConfig.java) asks for HTTP
Basic everywhere except on the public paths:

```java
http
    .authorizeHttpRequests(auth -> auth
        .requestMatchers(security.publicPaths().toArray(String[]::new)).permitAll()   // app.security.public-paths
        .anyRequest().authenticated())
    .httpBasic(Customizer.withDefaults())
    .csrf(csrf -> csrf.ignoringRequestMatchers("/api/**", "/actuator/**"))
    .build();
```

<img src="images/tables/README/security.webp" width="700" alt="Table: Security (/actuator/health/**, /actuator/info, /swagger-ui.html, /swagger-ui/, /v3/api-docs/, /error)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Security -->
| Public path                                        | Why                                                                                    |
|----------------------------------------------------|----------------------------------------------------------------------------------------|
| `/actuator/health/**`, `/actuator/info`            | probes have no password                                                                |
| `/swagger-ui.html`, `/swagger-ui/**`, `/v3/api-docs/**` | the API can be read without a login; trying it still needs one                    |
| `/error`                                           | otherwise a caller would get `401` instead of the real error                           |

</details>

There is no login page and no session. CSRF protection is off for the API and actuator, because their callers are
programs that send the password themselves and have no CSRF token.

<a id="actuator-endpoints"></a>

## <span style="color:hsl(116,80%,58%)">5. 📊 <a name="h-05-operations"><img src="images/icons/heading/README/05-operations.svg" height="36" align="middle" alt="Operations"></a></span>

The endpoints, and what each one is for, are in the [root README](../README.md#actuator-endpoints). Nothing is special
here, except that readiness depends on the database: `/actuator/health/readiness` is `UP` only while Postgres answers.

```bash
curl https://localhost:8081/actuator/health/readiness
curl -u admin:admin https://localhost:8081/actuator/auditevents            # who logged in
curl -u admin:admin -X POST https://localhost:8081/actuator/loggers/com.learning \
     -H 'Content-Type: application/json' -d '{"configuredLevel":"DEBUG"}'  # change a log level while running
```

<a id="quartz-logging-config"></a>

[`HeartbeatJob`](src/main/java/com/learning/discovery/user/job/HeartbeatJob.java) logs a line every minute, so that the
Quartz page in Spring Boot Admin has something to show. The log goes to `logs/user-service.log` in the repo root.

<a id="tests"></a>

## <span style="color:hsl(31,80%,58%)">6. 🧪 <a name="h-06-tests"><img src="images/icons/heading/README/06-tests.svg" height="36" align="middle" alt="Tests"></a></span>

```bash
mvn -pl user-service verify      # needs Docker for the integration test, but no registry
```

**[`UserControllerTest`](src/test/java/com/learning/discovery/user/controller/UserControllerTest.java)** starts only
the web layer, with the real security rules and a mocked `UserService`:

<img src="images/tables/README/tests.webp" width="700" alt="Table: Tests (getUsersReturnsSeedList, getUserByIdReturnsMatch, getUserByUnknownIdReturns404ProblemDetail, nonNumericIdReturns400ProblemDetail, getUsersWithoutCredentialsReturns401)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Tests -->
| Test                                   | Checks                                            |
|----------------------------------------|---------------------------------------------------|
| `getUsersReturnsSeedList`              | `GET /api/users` → 200, 3 items, first is `Alice` |
| `getUserByIdReturnsMatch`              | `GET /api/users/2` → `Bob`, `bob@example.com`     |
| `getUserByUnknownIdReturns404ProblemDetail` | `GET /api/users/999` → 404 `application/problem+json`, `detail` "User 999 not found" |
| `nonNumericIdReturns400ProblemDetail`  | `GET /api/users/abc` → 400 `application/problem+json` |
| `getUsersWithoutCredentialsReturns401` | `@WithAnonymousUser` → 401                        |

</details>

**[`ClientCertificateSubjectFilterTests`](src/test/java/com/learning/discovery/user/config/ClientCertificateSubjectFilterTests.java)**
check who may call: an allowed certificate, a wrong one, and none.

**[`UserServiceApplicationIT`](src/test/java/com/learning/discovery/user/UserServiceApplicationIT.java)** starts the
whole service with a throwaway Postgres from Testcontainers:

<img src="images/tables/README/test-checks.webp" width="860" alt="Table: Test, Checks (fullStackReturnsFlywaySeededUsersOverHttp, unknownUserReturns404, readinessIncludesDb, healthEndpointReportsUp, sbaEndpointsAreExposed, apiWithoutCredentialsReturns401, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Test                                           | Checks                                                                                                      |
|------------------------------------------------|-------------------------------------------------------------------------------------------------------------|
| `fullStackReturnsFlywaySeededUsersOverHttp`    | authed `GET /api/users` → 2xx, 5 items                                                                      |
| `unknownUserReturns404`                        | authed `GET /api/users/999` → 404                                                                           |
| `readinessIncludesDb`                          | anonymous `GET /actuator/health/readiness` → `components.db.status: UP`                                     |
| `healthEndpointReportsUp`                      | anonymous `GET /actuator/health` → `status: UP`                                                             |
| `sbaEndpointsAreExposed`                       | authed `GET /actuator` has `_links` for `sbom`, `jolokia`, `httpexchanges`, `auditevents`                   |
| `apiWithoutCredentialsReturns401`              | anonymous `GET /api/users` → 401                                                                            |
| `sensitiveActuatorEndpointRequiresCredentials` | anonymous `/actuator/quartz` → 401; authed `/actuator/quartz/jobs/demo/heartbeatJob` → `name: heartbeatJob` |
| `openApiSpecIsPublicAndDeclaresBasicAuth`      | anonymous `/v3/api-docs` → `basicAuth` scheme, server URL `/`, documented 404 on `/api/users/{id}`          |
| `swaggerUiIsPublic`                            | anonymous `/swagger-ui.html` → 2xx (redirect followed)                                                      |

</details>

<a id="gotchas"></a>

## <span style="color:hsl(169,80%,58%)">7. ⚠️ <a name="h-07-gotchas"><img src="images/icons/heading/README/07-gotchas.svg" height="36" align="middle" alt="Gotchas"></a></span>

- **The login must be the same in every module.** It also logs this service in to the registry, so with a different
  `ACTUATOR_USER` or `ACTUATOR_PASSWORD` the service never appears there. The log says `401`.
- **`/actuator/startup` is missing in tests.** `main()` installs what it needs, and `@SpringBootTest` doesn't call
  `main()`.
- **`/actuator/sbom` needs a Maven build.** The file comes from a plugin in the root `pom.xml`, so a build by the IDE
  alone doesn't have it.
- **Some endpoints are dangerous.** Whoever knows the shared password can stop the service, change its configuration or
  download its memory with all secrets. And the health details are visible without any password. Fine for a demo on
  your machine only.
- **Logins and HTTP exchanges are remembered in memory only,** in a small buffer. That isn't an audit trail.

<a id="qa"></a>

## <span style="color:hsl(306,80%,58%)">8. ❓ <a name="h-08-q-a"><img src="images/icons/heading/README/08-q-a.svg" height="36" align="middle" alt="Q&amp;A"></a></span>

<a id="qa-sba-call-options"></a>

**Q1. What are the different ways Spring Boot Admin can call `user-service`, and what does `user-service` need for each?**

The same as for every service here. Spring Boot Admin finds the address in Eureka, logs in with the credentials that
`user-service` puts in its Eureka metadata, and shows its own certificate. So `user-service` needs `user.name` and `user.password`
in `eureka.instance.metadata-map`, the endpoints listed in `management.endpoints.web.exposure.include`, and
`CN=admin-server,OU=learning-spring-cloud` among its allowed subjects.

The alternatives are an SBA client inside the service, a fixed list, or Kubernetes for the address, and OAuth2, an API
key or credentials kept in `admin-server` for the login.
[Ways for Spring Boot Admin to call a service](../docs/spring-boot-admin-connection.md) compares them, with the
configuration for each side.

<a id="qa-contract-drift-usersummary"></a>

**Q2. 🔥 `order-service` maps this API onto its own `UserSummary(id, name, email)` record. What happens when
`user-service` adds, renames or retypes a field, and how do you catch it before production?**

- ***Every kind of break looks the same from outside: `"user": null`, or a null field, with status 200.***
  `UserClient.fetchUser` turns every failed call into "no user" and leaves only a warning in its log. Jackson fills
  missing properties with `null`, and that doesn't even log anything.

<img src="images/tables/README/q-a.webp" width="700" alt="Table: Q&amp;A (Add phone, Rename name → fullName, Retype id Long → UUID string, Move or remove /api/users/{id})">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Q&A -->
| Change in `User` (this service)        | Effect in `order-service`                                                                                         |
|----------------------------------------|-------------------------------------------------------------------------------------------------------------------|
| Add `phone`                            | usually harmless: unknown properties are ignored, as long as the mapper doesn't fail on them (see below)          |
| Rename `name` → `fullName`             | ***silent data loss***: `UserSummary.name` is `null`, response still 200                                           |
| Retype `id` `Long` → UUID string       | deserialisation fails → a `RestClientException` subtype → caught → `user: null`, so it looks like an outage      |
| Move or remove `/api/users/{id}`       | 404 → `HttpClientErrorException` → caught → `user: null`                                                           |

</details>

- ***Which mapper decides?*** `UserClient` uses a plain `RestClient.builder()` from `order-service`'s
  `LoadBalancerConfig`, ***not*** Boot's auto-configured builder. So `spring.jackson.*` settings don't apply to it;
  the framework's default converter configuration decides whether unknown properties fail. Don't assume, pin it with a
  test.
- ***Catch it before production***:
  - ***Consumer-driven contract tests*** (Spring Cloud Contract or Pact). `order-service` publishes "I call
    `GET /api/users/{id}` and need `id`, `name`, `email`", and `user-service`'s build fails if it breaks that.
  - ***OpenAPI diff in CI*** — springdoc already serves `/v3/api-docs`. Diff the generated spec against the last
    release and fail on removed or renamed fields and type changes.
  - ***Tolerant reader on the consumer*** — read only the fields you need, ignore unknown ones. ***Additive-only changes
    on the provider***; breaking changes go to a new version (`/api/v2/users` or a versioned media type), and both run
    until consumers have moved.
- ***Make it visible at runtime*** — count fallbacks by cause (404 vs 5xx vs deserialisation) in `UserClient`, and alert
  on deserialisation errors. They are never transient. See
  [order-service Q5](../order-service/README.md#qa-create-order-design) for splitting the error cases.
- ***Data minimisation while you're there*** — `/with-user` probably only needs `name` for display. Every extra field in
  `UserSummary` (here, `email`) is PII copied into another service's responses.

<a id="qa-email-uniqueness-create"></a>

**Q3. 🔥 Add `POST /api/users` on top of `email … UNIQUE`. Why do case, a check-then-insert race and the current `id`
column each break it, and what should the API return?**

- ***Let the database enforce uniqueness on a normalised value, and turn the constraint violation into a `409`.*** A
  pre-check in Java is UX, not a guard.
- ***Case*** — `UNIQUE` on `VARCHAR` is case-sensitive, so `Alice@Example.com` and `alice@example.com` are two
  accounts. Fix: a unique index on `lower(email)` (or the `citext` type), and normalise on write (trim, lower-case).
- ***Race*** — `existsByEmail()` followed by `save()` lets two concurrent requests both pass the check. One insert then
  violates the constraint → `DuplicateKeyException` (a `DataIntegrityViolationException`). Today that reaches
  `ApiExceptionHandler`'s catch-all and becomes a ***500 "Unexpected error"***. Map it explicitly:

```java
@ExceptionHandler(DuplicateKeyException.class)
ProblemDetail duplicate(DuplicateKeyException ex) {
    ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, "A user with this email already exists");
    p.setTitle("Conflict");
    return p;
}
```

- ***`id` has no generator*** — `users.id` is `BIGINT PRIMARY KEY` (V1) and `User` is a record with `@Id Long id`.
  Spring Data JDBC treats an entity with a non-null id as ***existing***, so `save(new User(6L, …))` issues an `UPDATE`
  that matches 0 rows and throws. Options: a Flyway migration to `GENERATED BY DEFAULT AS IDENTITY` (restart above the
  seeded 5) and save with `id = null`, or keep client ids and call `JdbcAggregateTemplate.insert(...)` /
  implement `Persistable`.
- ***What to return***:

<img src="images/tables/README/what-to-return.webp" width="700" alt="Table: What to return (Created, Invalid email format, Duplicate, admin/internal API, Duplicate, public sign-up)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: What to return -->
| Case                              | Response                                                                  |
|-----------------------------------|---------------------------------------------------------------------------|
| Created                           | `201` + `Location: /api/users/{id}`                                        |
| Invalid email format              | `400` (validation)                                                        |
| Duplicate, admin/internal API     | `409` ProblemDetail                                                       |
| Duplicate, ***public sign-up***   | the same `202 "check your inbox"` as a fresh sign-up, plus an email to the owner. A `409` here tells anyone which emails are registered (account enumeration) |

</details>

- ***Retries*** — a client retrying after a timeout gets `409` for its own successful create. Accept an
  `Idempotency-Key` ([order-service Q5](../order-service/README.md#qa-create-order-design)), or return `200` with the
  existing user when the payload is identical.

<a id="qa-object-level-authorization"></a>

**Q4. 🔥 Any authenticated caller can read any user by a sequential id. What is this vulnerability called, why can't
the gateway fix it, and how do you fix it in this service?**

- ***Broken Object Level Authorization (BOLA / IDOR) — #1 in the OWASP API Security Top 10 (2023 edition).***
  `GET /api/users/{id}` checks *who you are* (Basic auth) but not *whether this object is yours*. Ids are 1, 2, 3…,
  so a loop dumps every name and email. `GET /api/users` does it in one call.
- ***Why the shared `admin` user hides it*** — today every caller is the same principal, so "own data" means
  nothing. The credential problem itself is covered in root
  [FAQ 12.10](../README.md#faq-shared-credentials-blast-radius). Even after per-user tokens arrive, BOLA remains
  unless the service checks ownership.
- ***Why the gateway can't fix it*** — it matches paths, not ownership. Knowing that user 42 owns `/api/users/42`
  (or, later, an order) needs this service's data. Coarse rules belong at the edge; object rules belong in the
  service that owns the object.
- ***Fix in `user-service`*** (after moving to JWTs):

```java
@EnableMethodSecurity   // on a @Configuration class
// ...
@PreAuthorize("#id.toString() == authentication.token.claims['user_id'] or hasAuthority('SCOPE_users:read:any')")
@GetMapping("/api/users/{id}")
User getUser(@PathVariable Long id) { ... }
```

  - End users read only themselves. `order-service` gets a client-credentials token with `users:read:any`, so
    `/with-user` keeps working, but now as an explicit, auditable permission.
  - `GET /api/users` (the full list) needs an admin scope, plus pagination.
  - Return ***404, not 403***, for someone else's id, so the API doesn't confirm which ids exist.
- ***Non-sequential public ids (UUIDs) slow enumeration down but aren't authorization.*** Use them as well, not
  instead.
- ***Test it*** — a slice test per endpoint: user A requests B's id → 404, and the service token → 200. BOLA comes back
  every time someone adds an endpoint and forgets the rule; this test catches that.

<a id="qa-read-replicas-routing"></a>

**Q5. 🔥🔥 Reads on `user-service` grow 20×. Do you add Postgres read replicas, and if so how do you route reads, keep
read-your-writes and survive a failover?**

***First prove the database is the bottleneck. Primary-key lookups are cheap, so replicas are mostly for
availability and geography, not throughput.*** If you add them, route read-only transactions to the replica and pin
"just wrote" reads to the primary.

- ***Estimate before building*** — `findById` is an index lookup well under a millisecond. At 5,000 req/s × ~1 ms
  ≈ ***5 busy connections***, inside Hikari's default pool of 10. The likelier limits are Tomcat threads, the pool
  size, and serialisation. Cheaper first steps:
  - a short-TTL cache for user profiles (they rarely change);
  - pagination on `GET /api/users`;
  - more `user-service` instances (the Eureka load balancer already spreads `order-service` and gateway calls).
- ***Routing, if you do add replicas***:
  - an `AbstractRoutingDataSource` with `primary` and `replica` targets, keyed on
    `TransactionSynchronizationManager.isCurrentTransactionReadOnly()`;
  - wrapped in a `LazyConnectionDataSourceProxy`, so the connection is fetched ***after*** the transaction's
    read-only flag is set;
  - `@Transactional(readOnly = true)` on read services. Spring Data JDBC's repository `find*` methods already run
    read-only.
- ***Read-your-writes*** — replicas lag (milliseconds normally, seconds or more under load). A user updates their
  email, and the next GET returns the old one:

<img src="images/tables/README/strategy-cost.webp" width="700" alt="Table: Strategy, Cost (&quot;Own profile&quot; reads always go to the primary, Stick to the primary for N seconds after this user writes (flag in the token/session/cache), Wait until the replica has replayed the write's WAL …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Strategy                                         | Cost                                                    |
|--------------------------------------------------|---------------------------------------------------------|
| "Own profile" reads always go to the primary     | simple; most reads still go to the replica              |
| Stick to the primary for N seconds after this user writes (flag in the token/session/cache) | needs shared state across instances |
| Wait until the replica has replayed the write's WAL position (compare LSNs) | exact, but complex and adds latency    |

</details>

- ***Failover*** — the primary dies and a replica is promoted (by your HA tooling or the managed service). pgjdbc
  accepts several hosts and `targetServerType=primary` (or `preferSecondary` for the read pool), so connections find
  the new primary without a config change. In-flight transactions fail, so retry idempotent reads only.
- ***Traps in this module***:
  - ***Readiness*** — `include: readinessState,db`. If the db health check covers the replica too, a replica outage
    takes every instance out of rotation, even though the primary could serve reads. Same lesson as
    [order-service Q3](../order-service/README.md#qa-postgres-outage-readiness).
  - ***Flyway*** must run against the primary only. Give it its own datasource or URL.
  - ***docker-compose*** starts a single Postgres (PostgreSQL 19 on 5432). Testing lag needs a real replica (a
    streaming-replication container pair), or the read-your-writes bug only appears in production.
- ***Monitor*** — replica lag (seconds and bytes), share of reads on the replica, pool wait time per target, and
  stale-read complaints after profile updates.

<a id="qa-gdpr-erasure-design"></a>

**Q6. 🔥🔥 A user asks to be erased (GDPR). Design deletion across `user-service`, `order-service`, logs, traces and
backups.**

***`user-service` owns the person. Erase there, publish an erasure event other services must act on, keep only
pseudonymous ids elsewhere, and handle what can't be edited (logs, backups) with retention limits or
crypto-shredding.*** GDPR asks for erasure without undue delay, within one month by default (as of 2026). Records you
are legally required to keep (e.g. invoices) are an exception.

- ***Map the personal data first*** (this repo):

<img src="images/tables/README/map-the-personal-data-first-this-repo.webp" width="700" alt="Table: Map the personal data first (this repo) (users (this service's Postgres), orders.user_id (order-service), /with-user responses, logs/user-service.log, Zipkin traces, httpexchanges, Heap dumps, Postgres backups)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Map the personal data first (this repo) -->
| Where                                        | What                                     | Action                                                                 |
|----------------------------------------------|------------------------------------------|------------------------------------------------------------------------|
| `users` (this service's Postgres)            | name, email                              | delete, or anonymise (`email = 'erased-<id>@invalid'`, which keeps the `UNIQUE` constraint happy) |
| `orders.user_id` (`order-service`)           | a pseudonymous id, no name or email      | keep: orders are financial records; once the user row is gone, the id no longer identifies anyone |
| `/with-user` responses                       | name + email, assembled on each call     | nothing stored; after erasure `user-service` returns 404, so `user: null` |
| `logs/user-service.log`, Zipkin traces, `httpexchanges` | ids in URLs; PII only if someone logs it | keep PII out of logs (log ids, not emails); rely on retention limits (Zipkin here is in-memory) |
| Heap dumps, Postgres backups                 | everything                               | can't be edited: retention window + an erasure ledger, or crypto-shredding |

</details>

- ***Flow***:

<img src="images/diagrams/readme-01-q-a.jpg" width="1000" alt="Q&amp;A">

- ***Outbox + at-least-once*** — the erase and the event commit together. Consumers are idempotent (erasing twice is
  fine) and acknowledge into the ledger, so you can show the regulator when every copy was handled.
- ***Snapshots*** — if orders later copy the customer's name or address (as product data is snapshotted in
  [product-service Q6](../product-service/README.md#qa-order-product-reference)), those columns are PII. Scrub them,
  or keep them under the legal-retention exception with restricted access.
- ***Backups*** — you can't rewrite a backup:
  - ***Ledger replay*** — keep the erased ids (pseudonymous). After any restore, re-apply erasures before the database
    goes live.
  - ***Crypto-shredding*** — encrypt PII columns with a per-user key held in a key store, and delete the key to erase.
    Every backup becomes unreadable for that user at once. The cost: key management on every read.
- ***Edge cases*** — the same email re-registering (allowed once erased), erasure while an order is in flight (finish
  or cancel first), and a request coming in through a service that doesn't own the user (forward it to
  `user-service`; never delete locally).
- ***Monitor*** — ledger entries older than N days that aren't complete, consumers that never ack, and a periodic scan
  of logs for email patterns (a PII-leak regression test).
