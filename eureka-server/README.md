# <span style="color:hsl(201,80%,58%)">eureka-server</span>

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🧭 [Overview](#overview)
2. 🚀 [Run it](#run-it)
3. 🤝 [How the nodes work together](#run-cluster)
4. ⏱️ [When an instance goes silent](#timing)
5. 🔐 [Security](#security)
6. 🔒 [HTTPS and mutual TLS](#https)
7. 📊 [Operations](#actuator-endpoints)
8. 🧪 [Tests](#tests)
9. ⚠️ [Gotchas](#gotchas)
10. ❓ [Q&A](#qa)
    - 10.1 [What is self-preservation mode in Eureka?](#qa-self-preservation)
    - 10.2 🔥 [Lease expiry is 30 s and the sweep runs every 30 s — why can a crashed instance stay in this registry for ~90 s, and in callers' caches for ~3 min?](#qa-crash-eviction-timeline)
    - 10.3 🔥 [Self-preservation off, 5 of 9 instances killed at once — why don't all 5 disappear at the next eviction sweep?](#qa-eviction-cap)
    - 10.4 🔥 [A client registers with `peer1`, which dies before replicating — what do `peer2` and the client see, and how does the cluster heal?](#qa-lost-replication)
    - 10.5 🔥🔥 [All registry nodes are down for 10 minutes, then come back cold at the same moment — what do clients, the gateway and SBA experience, and how would you design the recovery?](#qa-full-outage-cold-restart)
    - 10.6 🔥🔥 [Scale this registry to 2,000 instances on 3 nodes with today's 10 s heartbeats — estimate the load, find the bottleneck, decide what to tune](#qa-registry-capacity)

The registry of this repo: the list of which service is running where. Every other module registers here, and every
caller reads the list from here. The [root README](../README.md#how-the-gateway-finds-services-via-eureka) shows what
the list is good for. This page explains the registry itself: how to run it as a cluster, and what it does when
something fails. How Eureka works inside, down to its classes, is in [Eureka internals](docs/eureka-internals.md).

<a id="overview"></a>

## <span style="color:hsl(288,80%,58%)">1. 🧭 <a name="h-01-overview"><img src="images/icons/heading/README/01-overview.svg" height="36" align="middle" alt="Overview"></a></span>

The module is almost only configuration. [`EurekaServerApplication`](src/main/java/com/learning/discovery/eureka/EurekaServerApplication.java)
has the annotation `@EnableEurekaServer`, which adds the registry, its REST API under `/eureka/`, and a dashboard.

One registry would be a single point of failure, so it runs as a **cluster** of two or three nodes that copy
everything to each other. All nodes are this same module. The Spring profile decides which one a process is:

<img src="images/tables/README/overview.webp" width="860" alt="Table: Overview (peer1, peer2, peer3)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Overview -->
| Profile | Port | `eureka.instance.hostname` | Dashboard              | Log file                      |
|---------|------|----------------------------|------------------------|-------------------------------|
| `peer1` | 8761 | `localhost`                | https://localhost:8761 | `logs/eureka-server-8761.log` |
| `peer2` | 8762 | `127.0.0.1`                | https://localhost:8762 | `logs/eureka-server-8762.log` |
| `peer3` | 8763 | `127.0.0.2`                | https://localhost:8763 | `logs/eureka-server-8763.log` |

</details>

Without a profile you get `peer1`. Each profile sets only the port and the host name; the rest of
[`application.yml`](src/main/resources/application.yml) is shared.

These settings differ from Eureka's defaults:

<img src="images/tables/README/these-settings-differ-from-eureka-s-defaults.webp" width="700" alt="Table: These settings differ from Eureka's defaults (register-with-eureka, fetch-registry, lease-renewal-interval-in-seconds (all modules), lease-expiration-duration-in-seconds (all modules), …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: These settings differ from Eureka's defaults -->
| Setting                                              | Value here                    | Why                                                                             |
|------------------------------------------------------|-------------------------------|---------------------------------------------------------------------------------|
| `register-with-eureka`, `fetch-registry`             | `true`                        | a node registers too, so it shows up in Spring Boot Admin; and a restarted node copies the list from another |
| `lease-renewal-interval-in-seconds` (all modules)    | 10 instead of 30              | crashes are noticed faster ([section 4](#timing))                               |
| `lease-expiration-duration-in-seconds` (all modules) | 30 instead of 90              | the same                                                                        |
| `expected-client-renewal-interval-seconds`           | 10 instead of 30              | must match the first of these, or the server expects too few heartbeats        |
| `eviction-interval-timer-in-ms`                      | 30 s instead of 60 s          | looks for dead instances more often                                             |
| `renewal-percent-threshold`                          | 0.5; 0.85 in the profile `prod` | self-preservation should not start when one demo service is stopped           |
| `eureka.environment`, `eureka.datacenter`            | `SIT`, `TX`                   | only labels at the top of the dashboard                                         |

</details>

Spring Boot 4.1.2, Spring Cloud 2025.1.4 and Java 27 (as of 2026);
[the parent sets the versions](../README.md#parent--bom-chain).

<a id="run-it"></a>

## <span style="color:hsl(66,80%,50%)">2. 🚀 <a name="h-02-run-it"><img src="images/icons/heading/README/02-run-it.svg" height="36" align="middle" alt="Run it"></a></span>

Start the registry before everything else, because the other modules need a place to register. From the repo root:

```bash
mvn -pl eureka-server spring-boot:run -Dspring-boot.run.profiles=peer1 &   # :8761
# wait until it is up: all nodes share one target/ folder
mvn -pl eureka-server spring-boot:run -Dspring-boot.run.profiles=peer2 &   # :8762
mvn -pl eureka-server spring-boot:run -Dspring-boot.run.profiles=peer3 &   # :8763, optional
```

Or build once and run the jar as often as you like:

```bash
mvn -pl eureka-server package -DskipTests
java -jar eureka-server/target/eureka-server-0.0.1-SNAPSHOT.jar --spring.profiles.active=peer1 &
java -jar eureka-server/target/eureka-server-0.0.1-SNAPSHOT.jar --spring.profiles.active=peer2 &
java -jar eureka-server/target/eureka-server-0.0.1-SNAPSHOT.jar --spring.profiles.active=peer3 &
```

**On macOS**, run `sudo ifconfig lo0 alias 127.0.0.2` once before you start `peer3`. Linux and Windows accept every
address that starts with 127 anyway.

<img src="images/tables/README/run-it.webp" width="700" alt="Table: Run it (Dashboard, The whole list, One service, Health)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Run it -->
| What              | URL                                             | Login                                         |
|-------------------|-------------------------------------------------|-----------------------------------------------|
| Dashboard         | https://localhost:8761/                         | `admin` / `admin`                             |
| The whole list    | https://localhost:8761/eureka/apps              | the same, with HTTP Basic                     |
| One service       | https://localhost:8761/eureka/apps/USER-SERVICE | the same                                      |
| Health            | https://localhost:8761/actuator/health          | none                                          |

</details>

```bash
export CURL_CA_BUNDLE=certs/out/ca.crt
curl -u admin:admin -H 'Accept: application/json' https://localhost:8761/eureka/apps
```

To use another login, set `ACTUATOR_USER` and `ACTUATOR_PASSWORD`, with the same values for **every** module.

<a id="run-cluster"></a>

## <span style="color:hsl(20,80%,58%)">3. 🤝 <a name="h-03-how-the-nodes-work-together"><img src="images/icons/heading/README/03-how-the-nodes-work-together.svg" height="36" align="middle" alt="How the nodes work together"></a></span>

A client knows all nodes but talks to one at a time. That node answers at once and tells the others afterwards:

<img src="images/diagrams/readme-01-how-the-nodes-work-together.jpg" width="1000" alt="How the nodes work together">

It works the same way for heartbeats and for goodbyes. There is no leader and no vote. For a moment the nodes can
disagree, and the next heartbeat puts that right ([Q4](#qa-lost-replication)).

**Everyone uses the same list of nodes.** `defaultZone` contains one URL per node, in the services and in the registry
itself. A service picks one of them and moves on to the next when it fails. A registry node leaves itself out and sends
its changes to the rest. It recognises itself by the **host name only, not the port**. That's why the three nodes have
three different names for the same computer. `zipkin-server` is the exception: it can only be given one URL, `peer1`.

**Two nodes are enough.** The third is then simply a node that is down. The other two list it under
`unavailable-replicas` on the dashboard and log this every 10 seconds, with a stack trace, until you start it:

```text
Network level connection to peer 127.0.0.2; retrying after delay
```

**Starting a node.** A new node first copies the list from one that is running
(`Got 8 instances from neighboring DS node`), so it is complete from the start. If all nodes start together, there is
nobody to copy from. They try again after 30 seconds, and `Started Eureka Server` appears that much later. They accept
registrations in the meantime.

**Check it.** Each dashboard shows the other nodes under `available-replicas`. Or read from one node what was
registered with another:

```bash
curl -u admin:admin https://127.0.0.1:8762/eureka/apps/USER-SERVICE
```

<a id="timing"></a>

## <span style="color:hsl(45,80%,50%)">4. ⏱️ <a name="h-04-when-an-instance-goes-silent"><img src="images/icons/heading/README/04-when-an-instance-goes-silent.svg" height="36" align="middle" alt="When an instance goes silent"></a></span>

**It says goodbye.** On a normal shutdown the service cancels its registration, and the entry is gone at once.

**It crashes.** Then only the missing heartbeats tell. The registry gives each instance a **lease**, a permission to be
on the list that every heartbeat extends. When the lease runs out, the next sweep removes the entry. With the
settings above that takes 60 to 90 seconds, not 30, because Eureka counts the lease time twice.
[Q2](#qa-crash-eviction-timeline) has the timeline, and what callers see until then.

**Many go silent at the same time.** That looks more like a broken network than like many crashes. So the registry
stops removing anything and keeps the last list it knows. This is **self-preservation**. The dashboard shows
`EMERGENCY! EUREKA MAY BE INCORRECTLY CLAIMING INSTANCES ARE UP …`, and it ends by itself when the heartbeats are back.
Here it starts when only half of the expected heartbeats arrive. [Q1](#qa-self-preservation) goes through the numbers.

<a id="security"></a>

## <span style="color:hsl(118,80%,58%)">5. 🔐 <a name="h-05-security"><img src="images/icons/heading/README/05-security.svg" height="36" align="middle" alt="Security"></a></span>

Everything needs the shared login, except health, info and the error page.
[`SecurityConfig`](src/main/java/com/learning/discovery/eureka/config/SecurityConfig.java) offers two ways to log in:
HTTP Basic for programs, and a form for people who open the dashboard.

```java
http
    .authorizeHttpRequests(auth -> auth
        .requestMatchers(security.publicPaths().toArray(String[]::new)).permitAll()   // app.security.public-paths
        .anyRequest().authenticated())
    .httpBasic(Customizer.withDefaults())
    .formLogin(Customizer.withDefaults())
    .csrf(csrf -> csrf.ignoringRequestMatchers("/eureka/**", "/actuator/**"))
    .build();
```

**CSRF protection must be off for `/eureka/**`.** Registering is a `POST` and a heartbeat is a `PUT`, and Eureka clients
have no CSRF token to send. With the protection on, all of them would get `403` and nothing could register. The same
goes for Spring Boot Admin and `/actuator/**`. The login form keeps its protection.

**The login is part of the URL.** The clients send Basic credentials because `defaultZone` contains them, and the nodes
log in to each other in the same way:

```yaml
eureka:
  client:
    service-url:
      defaultZone: https://admin:admin@localhost:8761/eureka/,…
```

<a id="https"></a>

## <span style="color:hsl(45,80%,55%)">6. 🔒 <a name="h-06-https-and-mutual-tls"><img src="images/icons/heading/README/06-https-and-mutual-tls.svg" height="36" align="middle" alt="HTTPS and mutual TLS"></a></span>

Every node speaks HTTPS only, with the certificate `CN=eureka-server,OU=learning-spring-cloud`. The
[root README](../README.md#https) explains the idea and [mutual-tls.md](../docs/mutual-tls.md) the steps. This is what is
special about the registry.

**Who may call.** All six services may, and the registry's own nodes. A certificate with any other subject gets `403`:

```bash
curl -u admin:admin --cert certs/out/dev-cli.crt --key certs/out/dev-cli.key https://localhost:8761/eureka/apps
# 403 client certificate subject not allowed: CN=dev-cli,OU=learning-spring-cloud
```

A caller **without** a certificate may still come in with the password. Browsers and curl have none, and neither has
`zipkin-server`.

**Replication is stricter.** Under `/eureka/peerreplication/**` a certificate is required. Otherwise a stolen password
would be enough to pose as a registry node and put false addresses on the list.

**Replication needs its own bean.** Spring Cloud can be told which certificates to use for the node's own registration,
but not for the connections between the nodes. Those would trust only the public CAs of the JDK and refuse ours.
[`EurekaTlsConfig`](src/main/java/com/learning/discovery/eureka/config/EurekaTlsConfig.java) therefore has its own
`TlsPeerEurekaNodes`, which builds the same client with our certificates. The price: a changed `defaultZone` isn't
picked up by `/actuator/refresh`, only by the regular check every 10 minutes.

**What a problem looks like in the log:**

<img src="images/tables/README/what-a-problem-looks-like-in-the-log.webp" width="700" alt="Table: What a problem looks like in the log (Network level connection to peer 127.0.0.2; retrying after delay, PKIX path building failed, 403 POST /eureka/peerreplication/batch/ … client certificate required)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: What a problem looks like in the log -->
| Log line                                                                    | Meaning                                    |
|-----------------------------------------------------------------------------|--------------------------------------------|
| `Network level connection to peer 127.0.0.2; retrying after delay`          | the node isn't running                     |
| `PKIX path building failed`                                                 | the caller doesn't trust the CA            |
| `403 POST /eureka/peerreplication/batch/ … client certificate required`     | a node called without its certificate      |

</details>

<a id="actuator-endpoints"></a>

## <span style="color:hsl(256,80%,58%)">7. 📊 <a name="h-07-operations"><img src="images/icons/heading/README/07-operations.svg" height="36" align="middle" alt="Operations"></a></span>

The endpoints are in the [root README](../README.md#actuator-endpoints). Remember that `shutdown`, `restart` and
`POST /env` act on the registry everybody depends on.

<a id="quartz-logging-config"></a>

Each node writes its own log file, named after the port. The path is relative to the folder you started from.
[`HeartbeatJob`](src/main/java/com/learning/discovery/eureka/job/HeartbeatJob.java) logs a line every minute to give the
Quartz page in Spring Boot Admin something to show. It has nothing to do with the heartbeats of Eureka clients.

<a id="tests"></a>

## <span style="color:hsl(171,80%,58%)">8. 🧪 <a name="h-08-tests"><img src="images/icons/heading/README/08-tests.svg" height="36" align="middle" alt="Tests"></a></span>

```bash
mvn -pl eureka-server test
```

**[`EurekaServerApplicationTests`](src/test/java/com/learning/discovery/eureka/EurekaServerApplicationTests.java)**
starts one real node, without TLS and without looking for the others:

<img src="images/tables/README/tests.webp" width="700" alt="Table: Tests (contextLoads, dashboardIsServedAtRootWithCredentials, healthEndpointIsPublicAndReportsUp, registryApiRejectsAnonymousCallers, registryApiAcceptsBasicAuth, heartbeatForUnknownInstanceIsBare404, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Tests -->
| Test                                     | Checks                                                                                                           |
|------------------------------------------|------------------------------------------------------------------------------------------------------------------|
| `contextLoads`                           | `@EnableEurekaServer` context boots without errors                                                               |
| `dashboardIsServedAtRootWithCredentials` | `GET /` with Basic `admin:admin` → 2xx and body contains `Eureka`                                                |
| `healthEndpointIsPublicAndReportsUp`     | `GET /actuator/health` without auth → 200, `$.status == "UP"`                                                    |
| `registryApiRejectsAnonymousCallers`     | `GET /eureka/apps` without auth → 401                                                                            |
| `registryApiAcceptsBasicAuth`            | `GET /eureka/apps` with Basic → 200                                                                              |
| `heartbeatForUnknownInstanceIsBare404`   | heartbeat for an unregistered instance → bare `404` (no JSON body), see [Gotchas](#gotchas)                      |
| `sbaEndpointsAreExposedBehindAuth`       | `/actuator/quartz` anonymous → 401; `quartz`, `httpexchanges`, `auditevents`, `jolokia`, `sbom` with Basic → 200 |

</details>

**[`EurekaTlsTests`](src/test/java/com/learning/discovery/eureka/EurekaTlsTests.java)** leaves TLS on and makes real
connections: with the certificate of a node, without one, and with a client that doesn't trust the CA.

**[`ClientCertificateSubjectFilterTests`](src/test/java/com/learning/discovery/eureka/config/ClientCertificateSubjectFilterTests.java)**
check the rules for subjects, and the paths where a certificate is required.

**[`PeerProfilesTests`](src/test/java/com/learning/discovery/eureka/PeerProfilesTests.java)** read `application.yml`
without starting a server, and check the port, host name and log file for each combination of profiles.

<a id="gotchas"></a>

## <span style="color:hsl(308,80%,58%)">9. ⚠️ <a name="h-09-gotchas"><img src="images/icons/heading/README/09-gotchas.svg" height="36" align="middle" alt="Gotchas"></a></span>

- **A service doesn't appear and logs `401`.** Its `defaultZone` has no login in it, or a different one from the
  registry's.
- **Don't give the nodes the same host name.** Two nodes that are both called `localhost` each think the other one is
  itself, and never copy anything. A fourth node needs a fourth name, such as `127.0.0.3`.
- **Passwords are readable.** Everyone who can log in sees the `user.password` of every instance under `/eureka/apps`.
  The nodes also print their peer URLs, with the password, in the log at startup. Fine for a demo only.
- **The dashboard shows `EMERGENCY` right after a start.** The first full minute of heartbeats hasn't been counted yet.
- **The registry is stopped.** Services keep calling each other from their local copy, but nothing new becomes
  visible ([Q5](#qa-full-outage-cold-restart)).
- **`Root name ('timestamp') does not match expected ('instance')` in a client's log.** A node that doesn't know an
  instance answers its heartbeat with `404`, and the client then registers again. By default Spring Boot adds a JSON
  error body to that `404`. The client can't read it and never registers again.
  [`JerseyConfig`](src/main/java/com/learning/discovery/eureka/config/JerseyConfig.java) keeps the `404` empty, and the
  test `heartbeatForUnknownInstanceIsBare404` makes sure it stays that way.

<a id="qa"></a>

## <span style="color:hsl(223,80%,58%)">10. ❓ <a name="h-10-q-a"><img src="images/icons/heading/README/10-q-a.svg" height="36" align="middle" alt="Q&amp;A"></a></span>

<a id="qa-self-preservation"></a>

**Q1. What is self-preservation mode in Eureka?**

- ***A circuit breaker on eviction.*** When far fewer heartbeats arrive than expected, the server assumes the problem
  is ***the network between clients and the registry***, not that all those instances died at once — so it ***stops
  evicting expired leases*** and keeps serving the registry it has.
- ***Why:*** without it, a network partition would make every healthy instance miss its renewals, the server would
  evict them all, and clients (the gateway included) would fetch an empty registry and fail every call. A slightly
  stale registry is better than an empty one — the AP choice (see the root [FAQ](../README.md#faq-self-preservation)).
- ***When it trips:*** every minute the server compares ***Renews (last min)*** with ***Renews threshold*** (both on
  the dashboard):

```text
expected renews/min = registered instances × (60 / expected-client-renewal-interval-seconds)
renews threshold    = expected renews/min × renewal-percent-threshold
self-preservation   = renews (last min) <= renews threshold
```

- ***With this module's numbers*** (10 s heartbeats, threshold `0.5`): 8 registered instances → 8 × 6 = 48 expected
  renews/min → threshold 24. It trips only once half the instances go silent at the same time; under the
  `prod` profile (`0.85`) losing about 2 of 8 is enough.

<img src="images/tables/README/q-a.webp" width="700" alt="Table: Q&amp;A (Lease expired (no heartbeat for lease-expiration-duration-in-seconds, 30 s here), Graceful shutdown (client sends a cancel), New registrations, heartbeats, Dashboard)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Q&A -->
| | Self-preservation inactive | Self-preservation active |
|---|---|---|
| Lease expired (no heartbeat for `lease-expiration-duration-in-seconds`, 30 s here) | evicted at the next sweep (every 30 s here) | ***kept*** — shown as UP until renewals recover |
| Graceful shutdown (client sends a cancel) | removed at once | removed at once — cancels are always honoured |
| New registrations, heartbeats | processed | processed |
| Dashboard | normal | red `EMERGENCY! EUREKA MAY BE INCORRECTLY CLAIMING INSTANCES ARE UP WHEN THEY'RE NOT...` |

</details>

- ***It ends by itself*** — once renewals climb back above the threshold, eviction resumes and the zombie entries
  expire at the next sweep.
- ***Small clusters are the trap*** — with 2 instances, one crash is a 50 % drop, so at `0.85` the crashed instance is
  never evicted. That is why the local threshold here is `0.5`.
- ***False alarms after a restart*** — the first minute of renewals isn't counted in full yet, so the banner can show
  briefly; the threshold is also only recomputed on register/cancel and every
  `renewal-threshold-update-interval-ms` (default 15 min).
- ***Clients still have to cope with zombies*** — the registry may list a dead instance, so callers need timeouts and
  retries on another instance (Spring Cloud LoadBalancer retry, Resilience4j).
- ***Turning it off*** — `EUREKA_SELF_PRESERVATION=false` (`enable-self-preservation: false`): dead instances vanish
  within ~1.5 min ([Q2](#qa-crash-eviction-timeline)), but one network blip can wipe the registry. Acceptable on a single dev machine, not in production.

<a id="qa-crash-eviction-timeline"></a>

**Q2. 🔥 Lease expiry is 30 s and the sweep runs every 30 s here — why can a crashed instance stay in this registry for
~90 s, and in callers' caches for ~3 minutes?**

- ***Because Eureka counts the lease duration twice.*** `Lease.renew()` stores `now + duration` as the last-update
  time, and `isExpired()` then adds `duration` again — so a 30 s lease really expires ***60 s*** after the last
  heartbeat. The Eureka authors document this as a known minor bug they won't fix (it only affects crashed,
  not gracefully stopped, instances; checked against eureka-core 2.0.6, as of 2026).
- ***Timeline for a crash right after a heartbeat*** (`lease-expiration-duration-in-seconds: 30`,
  `eviction-interval-timer-in-ms: 30000`, self-preservation not tripped):

<img src="images/tables/README/t-s-event.webp" width="700" alt="Table: t (s), Event (0, 60, ≤ 90, ≤ 120, ≤ 150, ≤ ~185)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| t (s)   | Event                                                                                                  |
|---------|--------------------------------------------------------------------------------------------------------|
| 0       | last heartbeat; stored last-update = 30                                                                |
| 60      | lease counts as expired (30 + 30)                                                                      |
| ≤ 90    | next eviction sweep removes it (sweeps every 30 s; a late sweep adds its lag as compensation)          |
| ≤ 120   | read-only response cache refreshed from the read-write cache (`response-cache-update-interval-ms`, 30 s) |
| ≤ 150   | caller's registry delta fetch (`registry-fetch-interval-seconds`, default 30 s)                        |
| ≤ ~185  | Spring Cloud LoadBalancer instance cache expires (`spring.cloud.loadbalancer.cache.ttl`, 35 s)         |

</details>

- ***Graceful stop is different*** — the cancel removes the lease at once and invalidates the read-write cache; only
  the last three rows apply. The root [FAQ 12.9](../README.md#faq-worst-case-detection) stacks the client-side layers;
  this is the server-side half.
- ***Levers*** — a shorter lease (more false evictions on GC pauses), `eureka.server.use-read-only-response-cache:
  false` (reads hit the read-write cache, which is invalidated on every change — fresher, slightly more CPU), shorter
  client fetch and LB TTL (more registry traffic). In every case ***callers still need a retry on another instance***
  — you can shrink the window, never close it.

<a id="qa-eviction-cap"></a>

**Q3. 🔥 With self-preservation off, you kill 5 of 9 registered instances at once — why don't all 5 disappear at the
next eviction sweep?**

- ***Each sweep evicts at most `registrySize − (int)(registrySize × renewal-percent-threshold)` leases***, picked at
  random — independent of whether self-preservation is enabled.
- ***Here*** — threshold `0.5`, 9 instances: `9 − (int)(4.5) = 9 − 4 = 5` → all 5 can go in one sweep. Under `prod`
  (`0.85`): `9 − (int)(7.65) = 9 − 7 = 2` → 2 random ones per 30 s sweep, the rest linger for later sweeps (and the
  registry size shrinks each time, so the cap shrinks too).
- ***Why it exists*** — it is a second safety net against clock jumps or a long GC pause on the server itself:
  after a 2-minute stop-the-world pause every lease looks expired, and without the cap the first sweep would wipe
  the registry even with self-preservation off.
- ***Interview trap*** — "self-preservation off = everything expired is evicted at once" is wrong; the eviction cap
  and self-preservation are separate mechanisms that share the same threshold property.
- ***Consequence*** — after a large failure, zombie entries drain over several sweeps; callers must tolerate dead
  entries (timeouts, retry on the next instance) for minutes, not seconds.
- ***Watch*** — the dashboard's instance list against what is actually running, and the server log's eviction lines
  (`Evicting N items (expired=…, evictionLimit=…)`) to see the cap biting.

<a id="qa-lost-replication"></a>

**Q4. 🔥 A client registers with `peer1`, which dies before replicating it to `peer2`. What do `peer2` and the client
see, and how does the cluster heal?**

***It heals through the next heartbeat***: the client fails over to another node in its `defaultZone`, renews there,
gets `404` for an unknown instance, and re-registers — Eureka's registry is soft state rebuilt from heartbeats, not
from a replicated log.

- ***Replication is asynchronous and best-effort*** — `peer1` acknowledges the client first, then pushes the
  register to its peers in batches (marked as replication so peers don't re-replicate). A crash in between loses it;
  there is no quorum or write-ahead log.
- ***Between crash and heal*** — `peer2` doesn't list the instance; callers fetching from `peer2` (clients shuffle
  `defaultZone`, so roughly a third to a half of them) can't reach it — for at most one heartbeat interval (10 s here)
  plus their own cache layers.
- ***The healing step depends on a bare 404*** — the client only re-registers if it can read the renew response as a
  plain `404`. That's exactly what [`JerseyConfig`](src/main/java/com/learning/discovery/eureka/config/JerseyConfig.java)
  guarantees; without it the client logs a parse error and stays unregistered on that node (see [Gotchas](#gotchas)).
- ***Peer-to-peer variant*** — if a ***replicated*** heartbeat reaches a peer that doesn't know the instance, the peer
  answers `404` and the sender replicates a full register. If the peer holds a ***newer*** copy (higher
  `lastDirtyTimestamp`), it answers with a conflict and the sender takes the peer's version.
- ***Conflict rule on register*** — when a registration arrives for an instance the node already has, the copy with
  the newer `lastDirtyTimestamp` wins, so a late, stale replication can't overwrite fresher state.
- ***Why accept this*** — that's the AP trade ([root FAQ](../README.md#faq-eureka-ap)): writes never block on peers,
  and every client re-asserts its own state every 10 s, so any lost write is bounded by one renewal interval.

<a id="qa-full-outage-cold-restart"></a>

**Q5. 🔥🔥 All registry nodes are down for 10 minutes, then come back cold at the same moment. What do clients, the
gateway and SBA experience during and after, and how would you design the recovery?**

***During the outage, traffic between already-known instances keeps flowing from client caches; after a cold restart
the registry rebuilds itself from heartbeats within about one renewal interval — the dangerous part is the moment a
node serves a partial registry.***

- ***During the outage***
  - ***Clients keep their last good registry*** — a failed fetch doesn't clear the cache, so `lb://USER-SERVICE` and
    `UserClient` keep resolving known instances.
  - ***Nothing new is visible*** — instances started during the outage can't register; scaling out does nothing
    for callers. Instances that die stay in every cache, so errors grow over the 10 minutes.
  - ***`admin-server`*** can't discover anything new (see [Gotchas](#gotchas)); `zipkin-server` registers with
    `peer1` only.
- ***Cold restart***
  1. Each node tries to copy the registry from a peer and finds nobody, or somebody just as empty.
  2. ***It serves reads anyway.*** Netflix built in a protection: a node that copied 0 instances answers `403` to
     registry reads for 5 minutes (`wait-time-in-ms-when-sync-empty`), so clients keep their good cache. Spring Cloud
     turns that off by default, by counting "at least 1" instance (`eureka.instance.registry.default-open-for-traffic-count: 1`),
     so that a single node works at once. This module uses the default.
  3. Clients' next heartbeats get `404` → they re-register (bare 404 again, thanks to `JerseyConfig`). Within
     ~10 s of the nodes being up, the registry is complete again; replication spreads the registrations.
  4. Self-preservation's expected-renewal count starts from what was synced and grows with each register, so the
     threshold is briefly meaningless — don't read anything into banners in the first minutes.
- ***The trap: a partial registry*** — in those first seconds a node lists only the instances whose heartbeat has
  already reached it. A client that fetches now replaces its full cache with that short list → instances vanish from
  routing even though they're healthy, until the next fetch 30 s later.
- ***Design***:
  - Never restart all nodes together — rolling restarts, so every node syncs from a complete peer (registry intact).
  - Turn the 5-minute protection back on for a real cluster:
    `eureka.instance.registry.default-open-for-traffic-count: 0`. The price: after a cold start new clients get `403`
    for 5 minutes too, and nothing is evicted until the threshold is first recounted after 15 minutes.
  - If the nodes sit behind a load balancer, let them in only once the renews per minute approach the pre-outage value.
  - Clients: list every node in `defaultZone` (done here, except `zipkin-server`) so failover is automatic.
  - Callers: retries on another instance + circuit breakers, because during and after the outage caches are stale in
    both directions.
- ***Monitor*** — renews per minute vs the pre-incident baseline, registered instance count per node (they should
  converge), `403` rate on `/eureka/apps`, gateway 5xx.
- ***Alternative*** — a CP registry (Consul, etcd-backed Kubernetes Services) keeps state across restarts but refuses
  service without quorum; Eureka trades that for always answering. See [root FAQ](../README.md#faq-eureka-ap).

<a id="qa-registry-capacity"></a>

**Q6. 🔥🔥 Scale this registry to 2,000 instances on 3 nodes, keeping today's 10 s heartbeats. Estimate the load, find
the bottleneck, and decide what to tune.**

***Reads are cheap (served from the response cache); writes are the cost, because every heartbeat is replicated to
every other node — adding nodes adds read capacity, not write capacity.***

- ***Back-of-envelope*** (all numbers per cluster unless noted):

<img src="images/tables/README/back-of-envelope-all-numbers-per-cluster-unless-no.webp" width="700" alt="Table: Back-of-envelope (all numbers per cluster unless noted) (Client heartbeats, Replicated heartbeats, Delta fetches, Full fetch payload, Mass client restart)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Back-of-envelope (all numbers per cluster unless noted) -->
| Traffic                   | Formula                                     | Load                                            |
|---------------------------|---------------------------------------------|-------------------------------------------------|
| Client heartbeats         | 2,000 / 10 s                                | 200 req/s, spread over 3 nodes (~67/s each)     |
| Replicated heartbeats     | 200/s × (3 − 1) peers                       | 400 renewals/s, sent in batches                 |
| Delta fetches             | 2,000 / 30 s                                | ~67 req/s, mostly cache hits                    |
| Full fetch payload        | 2,000 × ~1–2 KB per instance (JSON + metadata) | ~2–4 MB per fetch before compression          |
| Mass client restart       | 2,000 full fetches                          | several GB in minutes — the real spike          |

</details>

- ***Bottlenecks, in order***
  1. ***Thundering herd of full fetches*** — a fleet-wide restart, or a delta hash mismatch on many clients, triggers
     full-registry downloads. Keep metadata small (today it carries `user.password`, tags and more on every
     instance).
  2. ***Replication fan-out*** — all-to-all; going from 3 to 5 nodes doubles the replicated writes in the cluster (from
     400/s to 800/s), and every node still processes all 200 heartbeats/s. Keep the cluster small (3) and scale reads
     with the response cache.
  3. ***Heartbeat rate*** — the 10 s interval is a demo choice for faster detection; at this size it triples write
     load for detection you then lose to caches anyway (see Q2).
- ***Tuning decision***
  - Heartbeats back to 30 s, lease 90 s (defaults) — and `expected-client-renewal-interval-seconds` back to 30 to
    keep the self-preservation maths right ([Q1](#qa-self-preservation)).
  - `renewal-percent-threshold` 0.85 (the `prod` profile): at 2,000 instances a 15 % drop is a meaningful signal,
    unlike in a 9-instance demo.
  - Keep the read-only response cache on and delta fetches on; jitter client start-up.
  - Size the server heap for the response cache (full payload × formats/encodings), not for the registry itself,
    which is only a few MB.
- ***When to stop scaling Eureka*** — beyond a single region or once the platform already has a registry (Kubernetes
  Services), the right move is the platform's discovery, not a bigger Eureka cluster (root README,
  [Where this fits](../README.md#where-this-fits)).
- ***Monitor*** — renews per minute vs threshold, replication batch failures in the server log, `/eureka/apps`
  latency and response size, GC pauses on the nodes (a long pause looks like a mass expiry — [Q3](#qa-eviction-cap)).
