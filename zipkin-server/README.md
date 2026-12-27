# <span style="color:hsl(13,80%,58%)">zipkin-server</span>

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🔭 [How traces get here](#how-spans-get-here)
2. 🚀 [Run](#run)
3. 📦 [Why this module has no parent and runs Boot 3.5](#no-parent-boot-35)
4. ⚙️ [Configuration](#configuration)
5. 🧪 [Tests](#tests)
6. ⚠️ [Gotchas](#gotchas)
7. ❓ [Q&A](#qa)
    - 7.1 🔥 [Sampling is 100 % and storage is in-memory — at 500 req/s through the gateway, what fails first, and does it hurt the services?](#qa-sampling-memory-capacity)
    - 7.2 🔥 [Every service sets `probability: 0.1` on its own — do you get 10 % complete traces or a mess of partial ones, and who actually decides?](#qa-head-sampling-who-decides)
    - 7.3 🔥 [Why do some spans start their own trace instead of joining the request's — e.g. `OrderCacheRefresher` runs, work handed to an executor, a Reactor chain?](#qa-context-propagation-boundaries)
    - 7.4 🔥🔥 [50 services, 5k req/s: keep every failed or slow (> 2 s) trace, but only ~1 % of the rest — design the pipeline](#qa-tail-sampling-pipeline)
    - 7.5 🔥🔥 [This module pins Boot 3.5, escapes the repo's BOM and relies on Zipkin's internal `@EnableZipkinServer` — as the architect, what are the risks and what is your plan?](#qa-boot35-internal-api-risk)

One request can pass through three services, and each of them writes its own log. To see where the time went, you need
the whole story in one place. That is a **trace**: a list of **spans**, one for each step, such as "the gateway calls
`order-service`, 12 ms". [Zipkin](https://zipkin.io) collects the spans, puts them together and draws them.

This module runs the Zipkin server as a Spring Boot application, so the whole demo starts with Maven and Zipkin needs no
Docker. The [root README](../README.md) shows where it fits.

<a id="how-spans-get-here"></a>

## <span style="color:hsl(151,80%,58%)">1. 🔭 <a name="h-01-how-traces-get-here"><img src="images/icons/heading/README/01-how-traces-get-here.svg" height="36" align="middle" alt="How traces get here"></a></span>

<img src="images/diagrams/readme-01-how-traces-get-here.jpg" width="1000" alt="How traces get here">

**Every service records its own spans.** The gateway and the three services have `spring-boot-starter-opentelemetry`. It
measures each incoming and outgoing request and sends the result to `http://localhost:9411/v1/traces`
(`OTLP_TRACES_ENDPOINT` changes the address). They do this in the background, so a request never waits for Zipkin.

**A header ties them together.** With each call a service sends `traceparent`, which contains the ID of the trace. The
next service continues that trace instead of starting its own. This is why `GET /api/orders/101/with-user` through the
gateway is a single trace across three services.

**OTLP is the language.** It is the protocol of OpenTelemetry, and Zipkin doesn't speak it by itself.
[`zipkin-module-otel`](https://github.com/openzipkin-contrib/zipkin-otel) adds a receiver for it, on the same port as the
UI. The services don't know that Zipkin is at the other end, so another tool could take its place.

**What is recorded.** Every request, because `management.tracing.sampling.probability` is `1.0`; the default would be one
in ten. Each service's `TracingConfig` leaves out the noise: actuator calls, heartbeats to the registry, and the
individual filters of Spring Security.

**From a trace to the logs.** Boot writes `[traceId-spanId]` into each line on the console, and `traceId` as a
field into the JSON files. Copy a trace ID from Zipkin and search for it in `logs/*.log`, or in Splunk with
`index=services traceId=<id>` ([Logs in Splunk](../README.md#logs-in-splunk)).

<a id="run"></a>

## <span style="color:hsl(256,80%,58%)">2. 🚀 <a name="h-02-run"><img src="images/icons/heading/README/02-run.svg" height="36" align="middle" alt="Run"></a></span>

```bash
mvn -pl zipkin-server spring-boot:run      # or: java -jar zipkin-server/target/zipkin-server-0.0.1-SNAPSHOT.jar
```

The UI is at http://localhost:9411, the health check at http://localhost:9411/health. Now send a request through three
services, wait five seconds, and press ***Run Query***:

```bash
curl -u admin:admin localhost:8080/api/orders/101/with-user
```

The trace has five spans: the gateway receives the request and calls `order-service`; `order-service` receives it and
calls `user-service`; `user-service` receives it.

**When to start it.** For the traces it doesn't matter. Services that start earlier lose the spans they can't send, and
nothing else. For its entry in Eureka it does: Zipkin tries three times to register when it starts, and then gives up. So
start the registry first if you want to see `ZIPKIN-SERVER` on the Eureka dashboard.

**It is missing in Spring Boot Admin.** Zipkin registers its host name, not its service name, as the name to be looked up
by. A search for `ZIPKIN-SERVER` therefore finds no instance.

<a id="no-parent-boot-35"></a>
<a id="why-this-module-has-no-parent-and-runs-boot-35"></a>

## <span style="color:hsl(288,80%,58%)">3. 📦 <a name="h-03-why-this-module-has-no-parent-and-runs-boot-3-5"><img src="images/icons/heading/README/03-why-this-module-has-no-parent-and-runs-boot-3-5.svg" height="36" align="middle" alt="Why this module has no parent and runs Boot 3.5"></a></span>

All other modules inherit Spring Boot 4.1 from the parent. Zipkin's server can't run on it. The current version, 3.6.1,
is built on **Spring Boot 3.5.12** and the web server Armeria. On Boot 4.1 it stops at startup with
`ClassNotFoundException: org.springframework.boot.web.server.Compression`, because Boot 4 moved that class.

A `<parent>` would replace Zipkin's libraries with the newer ones, so this module has none. Its [pom.xml](pom.xml) names
three artifacts, and the rest follows from them: `zipkin-server`, `zipkin-lens` (the UI) and `zipkin-module-otel`. The
module is still part of the root build and runs on Java 27 like the others.

**The bootstrap is borrowed.** There is no official way to put Zipkin into your own application any more. The public
annotation `@EnableZipkinServer` was last released in 2019, for Boot 2.1. This module uses the one of the same name in
`zipkin2.server.internal`, a package Zipkin keeps for itself, and copies what Zipkin's own `main` class does.
[Q5](#qa-boot35-internal-api-risk) weighs the risk.

<a id="configuration"></a>

## <span style="color:hsl(66,80%,50%)">4. ⚙️ <a name="h-04-configuration"><img src="images/icons/heading/README/04-configuration.svg" height="36" align="middle" alt="Configuration"></a></span>

There is no `application.yml` here. Zipkin reads files called `zipkin-server*.yml`, and the later ones in this table win:

<img src="images/tables/README/configuration.webp" width="700" alt="Table: Configuration (zipkin-server.yml, zipkin-server-shared.yml, zipkin-server-otel.yml, zipkin-server-learning.yml)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Configuration -->
| File                                                                        | Comes from                    | Content                                                                                 |
|-----------------------------------------------------------------------------|-------------------------------|-----------------------------------------------------------------------------------------|
| [zipkin-server.yml](src/main/resources/zipkin-server.yml)                   | this module, instead of the one in Zipkin's jar | only the list of the other three: `shared, otel, learning`           |
| `zipkin-server-shared.yml`                                                  | the `zipkin-server` jar       | every setting, with its environment variable (`QUERY_PORT`, `STORAGE_TYPE`, …)          |
| `zipkin-server-otel.yml`                                                    | the `zipkin-module-otel` jar  | switches the OTLP receiver on                                                           |
| [zipkin-server-learning.yml](src/main/resources/zipkin-server-learning.yml) | this module                   | the registry: `https://admin:admin@localhost:8761/eureka`, name `zipkin-server`         |

</details>

**One registry node only.** Zipkin accepts a single URL, so it registers with `peer1`, which tells the other nodes.

**HTTPS to the registry.** Zipkin has no setting for certificates.
[`DevCaTrust`](src/main/java/com/learning/discovery/zipkin/DevCaTrust.java) therefore makes our own CA the default trust
store of the whole process. Zipkin sends no certificate of its own; the registry accepts it with the password alone.
Zipkin's own port, 9411, is plain HTTP.

<a id="tests"></a>

## <span style="color:hsl(171,80%,58%)">5. 🧪 <a name="h-05-tests"><img src="images/icons/heading/README/05-tests.svg" height="36" align="middle" alt="Tests"></a></span>

```bash
mvn -pl zipkin-server verify      # needs neither Docker nor a registry
```

[ZipkinServerApplicationIT](src/test/java/com/learning/discovery/zipkin/ZipkinServerApplicationIT.java) starts the server
as `main()` does, on a random port. It sends one span to `/v1/traces` and reads it back from `/api/v2/trace/{id}`. It also
checks `/health` and the UI. The other services switch the export off in their tests.

<a id="gotchas"></a>

## <span style="color:hsl(220,80%,62%)">6. ⚠️ <a name="h-06-gotchas"><img src="images/icons/heading/README/06-gotchas.svg" height="36" align="middle" alt="Gotchas"></a></span>

<img src="images/tables/README/gotchas.webp" width="860" alt="Table: Gotchas (Failed to export spans ... Connection refused in service logs, Zipkin empty right after a request, Order and user spans in separate traces, Failed to register ... to Eureka, Traces gone after restart)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Gotchas -->
| Symptom                                                         | Cause                                                                                    | Fix                                                                                                     |
|-----------------------------------------------------------------|------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------|
| `Failed to export spans ... Connection refused` in service logs | zipkin-server not running                                                                | Start it; the services keep working without it                                                          |
| Zipkin empty right after a request                              | Boot batches spans (5 s schedule delay)                                                  | Wait a few seconds, re-run the query                                                                    |
| Order and user spans in separate traces                         | A `RestClient`/`WebClient` built without an `ObservationRegistry` sends no `traceparent` | Use Boot's builder, or set `.observationRegistry(..)` like `order-service`                              |
| `Failed to register ... to Eureka`                              | the registry (`peer1`) was not running when Zipkin started                                   | Start the registry, then restart Zipkin; or set `DISCOVERY_EUREKA_ENABLED=false` to stop trying. Traces work either way |
| Traces gone after restart                                       | in-memory storage                                                                        | Expected for the demo; `STORAGE_TYPE=elasticsearch`/`cassandra3`/`mysql` need the optional storage jars |

</details>

<a id="qa"></a>

## <span style="color:hsl(339,80%,58%)">7. ❓ <a name="h-07-q-a"><img src="images/icons/heading/README/07-q-a.svg" height="36" align="middle" alt="Q&amp;A"></a></span>

<a id="qa-sampling-memory-capacity"></a>

**Q1. 🔥 Sampling is 100 % and storage is in-memory. At 500 req/s through the gateway, what fails first — and does it
hurt the services?**

- ***History fails first, silently: in-memory storage keeps a fixed number of spans, so at that rate the UI only holds
  a few minutes of traces.*** The services are protected by a bounded, asynchronous export queue — they drop spans,
  not requests.
- ***Span rate*** — `/with-user` through the gateway is ~5 spans (gateway server + client, order server + client,
  user server); a plain `/api/users` is ~3. Call it ~4 on average → 500 × 4 = ***2,000 spans/s***.
- ***Zipkin side*** — `zipkin.storage.mem.max-spans` (`MEM_MAX_SPANS`, default 500,000 as of Zipkin 3.6) purges the
  oldest traces beyond that: 500,000 / 2,000 ≈ ***4 minutes*** of history. Heap use grows towards that cap (hundreds
  of MB); a trace an on-call engineer looks for 10 minutes later is already gone. Restart = everything gone.
- ***Service side*** — the OTel batch span processor buffers up to
  `management.opentelemetry.tracing.export.max-queue-size` (2,048 spans), exports in batches of 512 at least every 5 s
  (`schedule-delay`), and ***drops*** spans when the queue is full (Zipkin slow or down). The request path never waits
  on Zipkin. Costs that remain: CPU and allocation for creating every span at 100 % sampling, and a log line per failed
  export.
- ***Fix for real load***:

<img src="images/tables/README/fix-for-real-load.webp" width="700" alt="Table: Fix for real load (Sampling 0.01–0.1, Real storage, STORAGE_THROTTLE_ENABLED, Collector in between)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Fix for real load -->
| Lever                    | Effect                                                                    |
|--------------------------|---------------------------------------------------------------------------|
| Sampling 0.01–0.1        | 10–100× fewer spans; decided once at the edge (see [Q2](#qa-head-sampling-who-decides)) |
| Real storage             | `STORAGE_TYPE=elasticsearch`/`cassandra3` with a TTL (e.g. 7 days) instead of a span cap |
| `STORAGE_THROTTLE_ENABLED` | bounds concurrent storage writes and queues/drops beyond it instead of overloading the store |
| Collector in between     | buffering, batching, tail sampling ([Q4](#qa-tail-sampling-pipeline))       |

</details>

- ***Monitor*** — Zipkin's own collector metrics (spans received/dropped), exporter failures in service logs, heap
  on the Zipkin JVM.

<a id="qa-head-sampling-who-decides"></a>

**Q2. 🔥 Every service sets `management.tracing.sampling.probability: 0.1` on its own. Do you get 10 % complete traces
or a mess of partial ones — and who actually decides?**

- ***Complete traces: the first service in the request — the gateway — decides, and everyone downstream follows.***
  Boot configures a ***parent-based*** sampler (parent-based wrapping a trace-ID-ratio sampler, as of Boot 4.1): a span
  with a parent copies the parent's decision, only a root span rolls the dice.
- ***How the decision travels*** — the last field of the W3C `traceparent` header carries the sampled flag
  (`...-01` sampled, `...-00` not). The gateway's client span sends it; `order-service` honours it and passes it to
  `user-service` through the observed `RestClient`.
- ***Where it still breaks***:
  - ***Callers that bypass the gateway*** (SBA, a batch job, a teammate's `curl` straight to `:8082`) start a new
    root — so per-service probabilities still matter for them.
  - ***Clients that send their own `traceparent`*** — the gateway treats it as a parent: an external client can force
    100 % sampling (`-01`) and inflate your tracing bill, or pick trace IDs that collide. At a trust boundary, strip
    or re-root inbound trace headers, or only honour them from known callers.
  - ***Dropped observations*** — `TracingConfig` drops `/actuator/**` server observations; anything those requests
    call downstream becomes its own root trace.
- ***Trade-off*** — head sampling is cheap and consistent, but it decides ***before*** the outcome is known: at 10 %
  you keep 10 % of the errors too. Keeping all errors needs tail sampling ([Q4](#qa-tail-sampling-pipeline)).

<a id="qa-context-propagation-boundaries"></a>

**Q3. 🔥 Why do some spans start their own trace instead of joining the request's — e.g. `OrderCacheRefresher` runs,
work handed to an executor, a Reactor chain?**

- ***The current span lives in a thread-local; any hop to another thread that doesn't carry it over starts a fresh
  root.*** Some of these roots are intended, some are bugs.
- ***Intended roots*** — `OrderCacheRefresher`'s `@Scheduled` method runs with no incoming request, so each run is
  its own trace (Spring observes scheduled methods when an `ObservationRegistry` is present). Quartz jobs
  (`HeartbeatJob`) aren't observed at all. Both are fine — just don't expect them under a user's request.
- ***Bugs*** — a controller that hands work to an `ExecutorService`, `CompletableFuture.supplyAsync(...)` or
  `@Async`: the worker thread has no current span, so its client calls (e.g. to `user-service`) show up as separate
  traces and lose the end-to-end latency picture.
- ***Fixes*** (Micrometer context-propagation library, as of 2026):

<img src="images/tables/README/fixes-micrometer-context-propagation-library-as-of.webp" width="700" alt="Table: Fixes (Micrometer context-propagation library, as of 2026) (Spring TaskExecutor / @Async, Plain ExecutorService, Reactor (gateway, WebClient), Kafka/JMS/async messaging)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Fixes (Micrometer context-propagation library, as of 2026) -->
| Boundary                         | Fix                                                                                         |
|----------------------------------|---------------------------------------------------------------------------------------------|
| Spring `TaskExecutor` / `@Async` | `ContextPropagatingTaskDecorator` on the executor                                           |
| Plain `ExecutorService`          | wrap tasks with a `ContextSnapshot` captured on the calling thread                          |
| Reactor (gateway, `WebClient`)   | `spring.reactor.context-propagation=auto` — restores thread-locals from the Reactor context |
| Kafka/JMS/async messaging        | instrumented templates/listeners put `traceparent` in message headers                       |

</details>

- ***How to spot it*** — a trace that ends at a client call with nothing below it, while Zipkin shows the
  downstream span in another trace with the same timestamp. Grep the service log: the downstream line carries a
  different trace ID from the request line.
- ***Virtual threads*** don't change this — a new virtual thread still starts with no current span.

<a id="qa-tail-sampling-pipeline"></a>

**Q4. 🔥🔥 50 services, 5k req/s: keep every failed or slow (> 2 s) trace, but only ~1 % of the rest. Design the
pipeline.**

***Head sampling can't do it — the decision has to wait until the trace is finished, so put an OpenTelemetry Collector
tier with tail sampling between the services and the storage, and route all spans of a trace to the same collector.***

<img src="images/diagrams/readme-02-q-a.jpg" width="1000" alt="Q&amp;A">

- ***Services*** — sample 100 % (parent-based), export OTLP to a local/nearby collector: only
  `OTLP_TRACES_ENDPOINT` changes in this repo. Spans are cheap to ship, expensive to store.
- ***Tier 1*** — the load-balancing exporter hashes the trace ID, so every span of a trace lands on the same tier-2
  instance; without it, each instance sees fragments and can't judge the whole trace.
- ***Tier 2*** — `tail_sampling` processor with policies combined as OR: `status_code` = ERROR, `latency` > 2 s,
  `probabilistic` 1 %. It buffers each trace for a `decision_wait` (e.g. 10–30 s) before deciding.
- ***Capacity*** — 5k req/s × ~5 spans × ~1 KB × 30 s wait ≈ ***750 MB*** of buffered spans across tier 2, plus
  headroom; size by `num_traces` and memory limits, scale horizontally (consistent hashing keeps traces together).
  Stored volume: errors + slow + 1 % ≈ a few % of 25k spans/s.
- ***Failure modes***:
  - A span arriving after `decision_wait` (long async work) misses its trace's decision → set the wait above the
    p99.9 trace duration, accept rare orphans.
  - Tier-2 instance dies → its buffered traces are lost; acceptable for telemetry, don't add durability you'll pay
    for every second.
  - Rebalancing tier 2 briefly splits traces.
  - Collector down → services' bounded queues drop spans; the app is unaffected (see [Q1](#qa-sampling-memory-capacity)).
- ***Metrics vs traces*** — error-rate and latency SLOs come from metrics (100 % accurate, cheap); traces are for
  explaining individual requests. Don't build alerting on sampled traces.
- ***Trade-offs*** — more moving parts and memory vs head sampling's zero cost; a vendor backend with built-in tail
  sampling is the buy option.

<a id="qa-boot35-internal-api-risk"></a>

**Q5. 🔥🔥 This module pins Spring Boot 3.5, escapes the repo's BOM and relies on Zipkin's internal
`@EnableZipkinServer`. As the architect, what are the risks and what is your plan?**

***Treat it as a vendored third-party server, not as one of our Spring apps: the safest production path is to run
Zipkin's own released artifact (jar or container) — or replace it — rather than maintain a custom bootstrap on an
internal API.***

- ***Risks***:

<img src="images/tables/README/risks.webp" width="700" alt="Table: Risks (Internal API, Support window, Escapes governance, Two Boot lines in one build)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Risks -->
| Risk                     | Why here                                                                                                                         |
|--------------------------|----------------------------------------------------------------------------------------------------------------------------------|
| Internal API             | `zipkin2.server.internal.*` can change in any Zipkin release; the bootstrap copies `ZipkinServer`'s and must track it by hand        |
| Support window           | Boot 3.5 is the last 3.x line and its OSS support runs out in 2026 — check the Spring Boot support calendar; after that, fixes come only through Zipkin's own releases |
| Escapes governance       | no `<parent>`, own Boot 3.5.12 — the repo's BOM, dependency convergence and version rules don't apply; CVE fixes in Netty/Armeria/Jackson arrive only when Zipkin ships |
| Two Boot lines in one build | developers copy patterns between modules that don't apply to Boot 3.5 (property names, packages moved in Boot 4)            |

</details>

- ***Options***:
  1. ***Run Zipkin's released jar/container*** — same server, no custom code, upgrades are a version bump; Eureka
     registration and the OTLP module are configured by env vars and the module jar. Loses "one Maven build for
     everything", which is a convenience, not a requirement.
  2. ***Keep the module, contain it*** — pin and document why, SBOM + dependency scanning in CI (the repo already
     produces CycloneDX SBOMs for the other modules), a smoke IT (exists: OTLP post + `/api/v2/trace` read), and a
     scheduled job that tries the next Zipkin release.
  3. ***Replace the backend*** — services already speak OTLP, so swapping Zipkin for another OTLP-capable backend
     (Jaeger, Grafana Tempo, a vendor) is an endpoint change, ideally behind a collector ([Q4](#qa-tail-sampling-pipeline)).
- ***Decision*** — for a demo, option 2 is fine and teaches the bootstrap. For production, option 1 now, option 3
  when tail sampling or retention needs outgrow Zipkin; ***never*** fork the internal bootstrap further.
- ***Lesson*** — instrumenting with a vendor-neutral protocol (OTLP) is what makes the backend replaceable; the
  instrumentation in the four services needs no change in any option.
