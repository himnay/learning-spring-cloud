# <span style="color:hsl(28,80%,58%)">product-service</span>

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🧭 [Overview and REST API](#overview)
2. 🚀 [Run it](#run-and-credentials)
3. 📇 [Registration and security](#eureka-registration)
4. 📊 [Operations](#actuator-endpoints)
5. 🧪 [Tests](#tests)
6. ⚠️ [Gotchas](#gotchas)
7. ❓ [Q&A](#qa)
    - 7.1 [What are the different ways Spring Boot Admin can call `product-service`, and what does `product-service` need for each?](#qa-sba-call-options)
    - 7.2 🔥 [Prices are `BigDecimal` in Java and `NUMERIC(10,2)` in Postgres — where can money still go wrong between the database and a browser?](#qa-money-bigdecimal-pitfalls)
    - 7.3 🔥 [The catalogue is identical for every caller and read far more than it changes — why does nothing cache it today, and where would you cache it, given Basic auth on `/api/**`?](#qa-http-caching-basic-auth)
    - 7.4 🔥 [`/actuator/jolokia` is exposed, with CSRF off for `/actuator/**` — what can a caller with the credentials actually do to the JVM, and how do you lock it down?](#qa-jolokia-attack-surface)
    - 7.5 🔥🔥 [Add a `currency` column and rename `name` to `title` while 2 instances keep serving — design the Flyway migrations for zero downtime and rollback](#qa-zero-downtime-schema-change)
    - 7.6 🔥🔥 [Orders store the product as free text (`'Keyboard'`) with no id and no price — redesign how `order-service` references `product-service` data](#qa-order-product-reference)

Serves the product catalogue from its own Postgres, on port 8083. It has the same shape as
[`user-service`](../user-service/README.md), which explains that shape step by step. This page covers what is
different, and its [Q&A](#qa) is about money, caching and changing a schema. What all services share is in the
[root README](../README.md).

<a id="overview"></a>

## <span style="color:hsl(201,80%,58%)">1. 🧭 <a name="h-01-overview-and-rest-api"><img src="images/icons/heading/README/01-overview-and-rest-api.svg" height="36" align="middle" alt="Overview and REST API"></a></span>

<img src="images/tables/README/overview-and-rest-api.webp" width="700" alt="Table: Overview and REST API (GET /api/products, GET /api/products/{id})">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Overview and REST API -->
| Request                   | Returns                                                                        |
|---------------------------|--------------------------------------------------------------------------------|
| `GET /api/products`       | all products                                                                   |
| `GET /api/products/{id}`  | one product; `404` if the id is unknown, `400` if it isn't a number            |

</details>

Both need the login. The API can be tried in [Swagger UI](https://localhost:8083/swagger-ui.html). Nothing can be added
or changed through it. Flyway creates the table `products` and inserts these six:

<img src="images/tables/README/id-name-price.webp" width="700" alt="Table: id, name, price (201, 202, 203, 204, 205, 206)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| id  | name     | price  |
|-----|----------|--------|
| 201 | Keyboard | 49.99  |
| 202 | Monitor  | 199.99 |
| 203 | Mouse    | 19.99  |
| 204 | Laptop   | 999.00 |
| 205 | Headset  | 79.50  |
| 206 | Webcam   | 59.90  |

</details>

The record behind it uses `BigDecimal` for the price, because a `double` can't hold most decimal amounts exactly
([Q2](#qa-money-bigdecimal-pitfalls)):

```java
@Table("products")
public record Product(@Id Long id, String name, BigDecimal price) {}
```

The dependencies are the same as in [`user-service`](../user-service/README.md#overview). This service calls no other
one.

<a id="run-and-credentials"></a>

## <span style="color:hsl(256,80%,58%)">2. 🚀 <a name="h-02-run-it"><img src="images/icons/heading/README/02-run-it.svg" height="36" align="middle" alt="Run it"></a></span>

Docker must be running, and [the registry should be up](../README.md#run-order). Then, from the repo root:

```bash
mvn -pl product-service spring-boot:run

export CURL_CA_BUNDLE=certs/out/ca.crt
curl -u admin:admin https://localhost:8083/api/products/202
curl -u admin:admin -i https://localhost:8083/api/products/999         # 404
curl -u admin:admin http://localhost:8080/api/products/201             # through the gateway
```

### The database starts by itself

At startup, `spring-boot-docker-compose` runs [docker-compose.postgres.yml](../docker-compose.postgres.yml) and connects to the Postgres
in it, on `localhost:5432` (schema `product_service`). Flyway then creates the table and inserts the rows above
([migrations](src/main/resources/db/migration/)). With `java -jar`, start the container yourself; the
[order-service README](../order-service/README.md#run) explains the details, which are the same here.

### Port 8083 is already in use

Kafka Connect uses 8083 by default too. Stop it, or start this service on another port. Nobody else has to know,
because callers find the port in the registry:

```bash
docker ps --filter publish=8083            # who has the port?
mvn -pl product-service spring-boot:run -Dspring-boot.run.arguments=--server.port=8093
```

<a id="eureka-registration"></a>

## <span style="color:hsl(66,80%,50%)">3. 📇 <a name="h-03-registration-and-security"><img src="images/icons/heading/README/03-registration-and-security.svg" height="36" align="middle" alt="Registration and security"></a></span>

The service registers as `PRODUCT-SERVICE`, at `https://127.0.0.1:8083`. The settings are the ones explained for
[`user-service`](../user-service/README.md#eureka-registration).

<a id="security-in-detail"></a>

**Who may call:** with a certificate, only `gateway-service` and `admin-server`. `order-service` isn't on the list,
because it has no reason to call: orders store the product as text ([Q6](#qa-order-product-reference) questions that).
The [root README](../README.md#https) has a command that shows the `403`.

**Login:** HTTP Basic with the shared user, and the same public paths as in
[`user-service`](../user-service/README.md#security). Any user who is logged in may do everything; there are no roles.

<a id="actuator-endpoints"></a>

## <span style="color:hsl(116,80%,58%)">4. 📊 <a name="h-04-operations"><img src="images/icons/heading/README/04-operations.svg" height="36" align="middle" alt="Operations"></a></span>

The endpoints are listed in the [root README](../README.md#actuator-endpoints). As in the other two services, readiness
depends on Postgres.

```bash
curl -u admin:admin https://localhost:8083/actuator/startup | jq '.timeline.events | length'
curl -u admin:admin https://localhost:8083/actuator/quartz/jobs/demo/heartbeatJob
curl -u admin:admin -o heap.hprof https://localhost:8083/actuator/heapdump
curl -u admin:admin -X POST https://localhost:8083/actuator/shutdown       # stops the instance
```

<a id="quartz-logging-config"></a>

`HeartbeatJob` logs a line every minute, to give the Quartz page in Spring Boot Admin something to show. It can be
paused there, but only until the next restart, because the schedule is kept in memory. The log goes to
`logs/product-service.log` in the repo root.

**Stop it properly, and callers notice sooner.** On a normal shutdown the service removes itself from the registry.
After `kill -9` the entry stays for another 60 to 90 seconds, and the gateway may still send requests to it
([root FAQ 12.9](../README.md#faq-worst-case-detection)).

<a id="tests"></a>

## <span style="color:hsl(184,80%,58%)">5. 🧪 <a name="h-05-tests"><img src="images/icons/heading/README/05-tests.svg" height="36" align="middle" alt="Tests"></a></span>

```bash
mvn -pl product-service verify      # needs Docker for the integration test, but no registry
```

**[`ProductControllerTest`](src/test/java/com/learning/discovery/product/controller/ProductControllerTest.java)**
starts only the web layer, with the real security rules and a mocked `ProductService`:

<img src="images/tables/README/tests.webp" width="700" alt="Table: Tests (getProductsReturnsSeedList, getProductByIdReturnsMatch, getProductsWithoutCredentialsReturns401, getProductByUnknownIdReturns404ProblemDetail, nonNumericIdReturns400ProblemDetail)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Tests -->
| Test                                      | Checks                                                                     |
|-------------------------------------------|----------------------------------------------------------------------------|
| `getProductsReturnsSeedList`              | `GET /api/products` → `200`, 3 items, first is `Keyboard`                  |
| `getProductByIdReturnsMatch`              | `GET /api/products/202` → `200`, name `Monitor`, price `199.99`            |
| `getProductsWithoutCredentialsReturns401` | `@WithAnonymousUser` → `401` (proves the real `SecurityConfig` is applied) |
| `getProductByUnknownIdReturns404ProblemDetail` | `GET /api/products/999` → `404` `application/problem+json`            |
| `nonNumericIdReturns400ProblemDetail`     | `GET /api/products/abc` → `400` `application/problem+json`                 |

</details>

**[`ClientCertificateSubjectFilterTests`](src/test/java/com/learning/discovery/product/config/ClientCertificateSubjectFilterTests.java)**
check who may call: an allowed certificate, a wrong one, and none.

**[`ProductServiceApplicationIT`](src/test/java/com/learning/discovery/product/ProductServiceApplicationIT.java)**
starts the whole service with a throwaway Postgres from Testcontainers:

<img src="images/tables/README/test-checks.webp" width="700" alt="Table: Test, Checks (apiWithoutCredentialsReturns401, fullStackReturnsFlywaySeededProductsOverHttp, productByIdKeepsNumericPriceScale, unknownProductReturns404, readinessIncludesDatabase, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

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

</details>

The tests log in as `admin` / `admin`. If your shell exports another `ACTUATOR_PASSWORD`, they fail.

<a id="gotchas"></a>

## <span style="color:hsl(45,80%,58%)">6. ⚠️ <a name="h-06-gotchas"><img src="images/icons/heading/README/06-gotchas.svg" height="36" align="middle" alt="Gotchas"></a></span>

The [gotchas of `user-service`](../user-service/README.md#gotchas) apply here too: the shared login, the endpoints that
are missing in tests or without a Maven build, and the ones that are dangerous. Two more:

- **`jolokia` reaches further than it looks.** Whoever has the password can call any JMX operation of the JVM
  ([Q4](#qa-jolokia-attack-surface)).
- **A heap dump is large and contains the password** in plain text.

<a id="qa"></a>

## <span style="color:hsl(0,80%,58%)">7. ❓ <a name="h-07-q-a"><img src="images/icons/heading/README/07-q-a.svg" height="36" align="middle" alt="Q&amp;A"></a></span>

<a id="qa-sba-call-options"></a>

**Q1. What are the different ways Spring Boot Admin can call `product-service`, and what does `product-service` need for each?**

The same as for every service here. Spring Boot Admin finds the address in Eureka, logs in with the credentials that
`product-service` puts in its Eureka metadata, and shows its own certificate. So `product-service` needs `user.name` and `user.password`
in `eureka.instance.metadata-map`, the endpoints listed in `management.endpoints.web.exposure.include`, and
`CN=admin-server,OU=learning-spring-cloud` among its allowed subjects.

The alternatives are an SBA client inside the service, a fixed list, or Kubernetes for the address, and OAuth2, an API
key or credentials kept in `admin-server` for the login.
[Ways for Spring Boot Admin to call a service](../docs/spring-boot-admin-connection.md) compares them, with the
configuration for each side.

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

<img src="images/tables/README/q-a.webp" width="700" alt="Table: Q&amp;A (JSON number 49.99 (today), String &quot;49.99&quot; (@JsonFormat(shape = STRING)), Integer minor units 4999 + &quot;EUR&quot;)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Q&A -->
| Wire format                         | Pros                                     | Cons                                        |
|-------------------------------------|------------------------------------------|---------------------------------------------|
| JSON number `49.99` (today)         | natural, what OpenAPI shows              | clients parse to double                     |
| String `"49.99"` (`@JsonFormat(shape = STRING)`) | exact in every language        | clients must parse it into a decimal type   |
| Integer minor units `4999` + `"EUR"` | exact, easy to sum                      | everyone must know the currency's scale     |

</details>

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

<img src="images/tables/README/where-to-cache.webp" width="700" alt="Table: Where to cache (Browser / client, Conditional requests, CDN / shared proxy, In-process (Caffeine))">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Where to cache -->
| Layer                         | How                                                                                     | Saves                    | Catch                                                                                                 |
|-------------------------------|-----------------------------------------------------------------------------------------|--------------------------|-------------------------------------------------------------------------------------------------------|
| Browser / client              | `Cache-Control: private, max-age=60` from the controller                                | round-trips              | per client only; stale for up to `max-age`                                                            |
| Conditional requests          | `ETag` + `If-None-Match` → `304`                                                        | bandwidth                | `ShallowEtagHeaderFilter` hashes the ***rendered*** body, so the DB query still runs; a cheap "deep" ETag needs a version or `updated_at` column (this table has none) |
| CDN / shared proxy            | `Cache-Control: public, s-maxage=300`                                                   | origin load, latency     | only for public data; purge on change                                                                 |
| In-process (Caffeine)         | `@Cacheable`, as in [order-service, section 4](../order-service/README.md#caching)              | DB reads                 | one cache per instance; invalidation across instances ([order-service Q5](../order-service/README.md#qa-create-order-design)) |

</details>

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

<img src="images/tables/README/mbean-abuse.webp" width="700" alt="Table: MBean, Abuse (com.sun.management:type=HotSpotDiagnostic, com.sun.management:type=DiagnosticCommand, java.lang:type=Memory, Threading, Logback JMXConfigurator (only if  is in the logback config))">

<details><summary>Table as text (to search, copy and use the links)</summary>

| MBean                                    | Abuse                                                                                         |
|------------------------------------------|-----------------------------------------------------------------------------------------------|
| `com.sun.management:type=HotSpotDiagnostic` | `dumpHeap` to ***any path the process can write*** (fill the disk, drop secrets somewhere readable); `setVMOption` on manageable flags |
| `com.sun.management:type=DiagnosticCommand` | `jcmd` operations over HTTP: system properties (secrets passed as `-D`), VM flags, thread dumps; newer JDKs can also load agents, which means code execution if the attacker can place a file |
| `java.lang:type=Memory`, `Threading`     | force GCs in a loop, enable expensive CPU-time tracking: cheap denial of service              |
| Logback `JMXConfigurator` (only if `<jmxConfigurator/>` is in the logback config) | `reloadByURL` loads attacker-controlled config. This was the classic actuator-to-RCE chain in public write-ups |

</details>

- ***Why CSRF matters here*** — Jolokia also accepts GET requests (`/actuator/jolokia/exec/...`), and the
  `/actuator/**` CSRF exemption removes the token check for POSTs. Only the Basic credentials stand in the way, and
  every module shares them (root [FAQ 12.10](../README.md#faq-shared-credentials-blast-radius)).
- ***History*** — Jolokia has had its own CVEs (e.g. a JNDI injection in proxy mode in older 1.x releases). Keep it
  patched (2.6.5 here, from `learning-bom`, as of 2026), and keep proxy mode off.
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

<img src="images/tables/README/release-plan.webp" width="700" alt="Table: Release plan (N, N+1, N+2)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Release plan -->
| Release | Migration                                                                                     | Code                                                       | Old code still works? |
|---------|-----------------------------------------------------------------------------------------------|------------------------------------------------------------|-----------------------|
| N       | `V3`: `ADD COLUMN currency CHAR(3) NOT NULL DEFAULT 'EUR'`, `ADD COLUMN title VARCHAR(100)`, backfill `title = name` | unchanged (record still maps `name`)                      | yes: Spring Data JDBC selects explicit columns, so extra columns are ignored |
| N+1     | none (or a trigger keeping `name`/`title` in sync if anything writes)                         | `Product(id, title, price, currency)`; API keeps `name` as a deprecated alias | yes: `name` is still there |
| N+2     | `V4`: `title SET NOT NULL`, drop `name`, after the rollback window closes                      | alias removed once clients have migrated                   | N+1 code only        |

</details>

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

<img src="images/tables/README/getting-the-price-at-checkout.webp" width="700" alt="Table: Getting the price at checkout (Sync call to product-service on create, Local catalogue replica fed by ProductChanged events, Price quote: client gets a signed or stored quote (quoteId, price, expiry) and …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Getting the price at checkout -->
| Approach                                   | Consistency                                       | Availability / coupling                                    |
|--------------------------------------------|---------------------------------------------------|------------------------------------------------------------|
| Sync call to `product-service` on create   | price is current at commit time                   | orders depend on products being up (same trade-off as [order-service Q5](../order-service/README.md#qa-create-order-design)) |
| Local catalogue replica fed by `ProductChanged` events | eventually consistent (seconds)       | independent; needs event infrastructure and replay         |
| ***Price quote***: client gets a signed or stored quote (`quoteId`, price, expiry) and submits it | exact price shown = price charged; `409` if expired | one extra step; quotes must be tamper-proof          |

</details>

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
