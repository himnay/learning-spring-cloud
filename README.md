# <span style="color:hsl(13,80%,58%)">learning-spring-cloud</span>

Services that find each other by **name** instead of by address. Three small REST services, an API gateway and two
dashboards all register with a Eureka registry, and every call between them starts by looking a name up there.

This page tells the story of how the services work together. Each module has its own README for what happens inside it.

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🧩 [Modules](#modules)
2. 🚀 [Run order](#run-order)
3. ✅ [Verify](#verify)
4. 🔎 [How a request finds its service](#how-the-gateway-finds-services-via-eureka)
5. ⚖️ [Several instances of one service](#load-balancing)
6. 🔐 [Passwords: who may log in](#security-and-sba-features)
7. 🔒 [Certificates: which service is calling](#https)
8. 🖥️ [Spring Boot Admin: looking inside a running service](#spring-boot-admin)
9. 📡 [Actuator endpoints](#actuator-endpoints)
10. 🧪 [Tests and build](#tests)
11. 🗺️ [Where this fits: Spring Cloud/Netflix OSS vs Kubernetes](#where-this-fits)
12. ❓ [FAQ](#faq)
    - 12.1 [What happens if a service's port changes after a restart?](#faq-port-change)
    - 12.2 [How does the gateway route calls when there are multiple instances of the same service (load balancing)?](#faq-load-balancing)
    - 12.3 [Does every gateway call go through Eureka, or does the gateway cache service locations?](#faq-gateway-cache)
    - 12.4 [Why does `gateway-service` need Spring Cloud LoadBalancer at all if it already round-robins between instances?](#faq-why-loadbalancer)
    - 12.5 [`order-service` now calls `user-service` directly (`GET /api/orders/{id}/with-user`) — does that bypass Eureka, since it skips the gateway?](#faq-order-calls-user)
    - 12.6 [Eureka is CAP-theorem AP (favors Availability + Partition tolerance over Consistency) — what does that actually mean here, and what's the failure mode?](#faq-eureka-ap)
    - 12.7 [What does self-preservation protect against, and is turning it off ever wrong?](#faq-self-preservation)
    - 12.8 [Two `user-service` instances register with the same `instanceId` (e.g. identical `hostname:port` — common in containers with the same internal hostname) — what happens?](#faq-duplicate-instance-id)
    - 12.9 [What's the worst-case time between an instance actually going down and the gateway noticing and routing around it?](#faq-worst-case-detection)
    - 12.10 🔥 [One shared `admin` user, the caller's `Authorization` header forwarded as-is, the password in Eureka metadata — what is the blast radius of one leaked credential, and how would you redesign it?](#faq-shared-credentials-blast-radius)
    - 12.11 🔥 [`user-service` degrades to a 25 s p99 under load — what happens to `order-service` and the gateway, and why doesn't the `user: null` fallback save you?](#faq-slow-downstream-cascade)
    - 12.12 🔥 [Delete `order-service`'s `@Primary` plain `RestClient.Builder` and keep only the `@LoadBalanced` one — why does Eureka registration break, and what else silently changes?](#faq-primary-restclient-builder)
    - 12.13 🔥🔥 [Design a zero-error rolling redeploy of `user-service` (3 instances) while traffic flows through the gateway and through `order-service`'s direct `UserClient` — what fails today, and what sequence fixes it?](#faq-zero-error-rolling-deploy)
    - 12.14 🔥🔥 [Move this stack onto Kubernetes without a big-bang cutover — keep Eureka and the gateway or replace them, and how do you migrate service by service with rollback?](#faq-migrate-to-kubernetes)

<a id="modules"></a>

## <span style="color:hsl(288,80%,58%)">1. 🧩 <a name="h-01-modules"><img src="images/icons/heading/README/01-modules.svg" height="36" align="middle" alt="Modules"></a></span>

The solid arrows are the requests a user causes. The dotted ones run in the background all the time: every service
tells the registry it is alive, and the admin dashboard asks every service how it is doing.

<img src="images/diagrams/readme-01-modules.jpg" width="689" alt="Modules">

<img src="images/tables/README/modules.webp" width="860" alt="Table: Modules (eureka-server, user-service, order-service, product-service, gateway-service, admin-server, zipkin-server)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Modules -->
| Module (README)                                | Port               | What it does                                                                                         | API and UI                                                                                                                    |
|------------------------------------------------|--------------------|------------------------------------------------------------------------------------------------------|-------------------------------------------------------------------------------------------------------------------------------|
| [`eureka-server`](eureka-server/README.md)     | 8761–8763 (https)  | the registry: one module, started two or three times, each node copying to the others                | https://localhost:8761                                                                                                        |
| [`user-service`](user-service/README.md)       | 8081 (https)       | users, in its own Postgres                                                                           | `GET /api/users`, `/api/users/{id}`, [Swagger UI](https://localhost:8081/swagger-ui.html)                                     |
| [`order-service`](order-service/README.md)     | 8082 (https)       | orders, in its own Postgres, with a cache; calls `user-service` itself for `/with-user`              | `GET /api/orders`, `/api/orders/{id}`, `/api/orders/{id}/with-user`, [Swagger UI](https://localhost:8082/swagger-ui.html)      |
| [`product-service`](product-service/README.md) | 8083 (https)       | products, in its own Postgres                                                                        | `GET /api/products`, `/api/products/{id}`, [Swagger UI](https://localhost:8083/swagger-ui.html)                               |
| [`gateway-service`](gateway-service/README.md) | 8080 (http)        | the one address clients need; routes `/api/users/**`, `/api/orders/**`, `/api/products/**`           | http://localhost:8080/swagger-ui.html, with one entry per service                                                            |
| [`admin-server`](admin-server/README.md)       | 8084 (https)       | Spring Boot Admin: health, metrics, logs and log levels of every service                             | https://localhost:8084                                                                                                        |
| [`zipkin-server`](zipkin-server/README.md)     | 9411 (http)        | optional: collects traces, so one request can be followed across services                            | http://localhost:9411                                                                                                         |

</details>

The login is `admin` / `admin` everywhere ([section 6](#security-and-sba-features)). An Insomnia collection with the
gateway requests is in [`gateway-service/insomnia_collection.json`](gateway-service/insomnia_collection.json), and
[load-tests](load-tests/README.md) puts traffic on the running stack with k6.

<a id="run-order"></a>

## <span style="color:hsl(256,80%,58%)">2. 🚀 <a name="h-02-run-order"><img src="images/icons/heading/README/02-run-order.svg" height="36" align="middle" alt="Run order"></a></span>

The registry goes first, because everyone else registers with it. The Spring services keep trying until they reach it,
so their order doesn't matter. Zipkin tries only for a moment: started before the registry, it collects traces as usual
but never appears on the Eureka dashboard.

You need Docker: `user-service`, `order-service` and `product-service` share one Postgres from
[docker-compose.postgres.yml](docker-compose.postgres.yml) (`localhost:5432`, database `postgres`, `admin` / `admin`), each with its own
schema. The first one to start brings it up, unless another of my projects did already: they all share it.

```bash
cd learning-spring-cloud
./certs/generate-certs.sh                    # once: a private CA and one certificate per service (section 7)

mvn -pl eureka-server spring-boot:run -Dspring-boot.run.profiles=peer1 &
# once peer1 is up (it builds eureka-server/target, which the other nodes reuse):
mvn -pl eureka-server spring-boot:run -Dspring-boot.run.profiles=peer2 &
mvn -pl eureka-server spring-boot:run -Dspring-boot.run.profiles=peer3 &   # optional third node

# once the registry is up:
mvn -pl user-service spring-boot:run &
mvn -pl order-service spring-boot:run &
mvn -pl product-service spring-boot:run &
mvn -pl gateway-service spring-boot:run &
mvn -pl admin-server spring-boot:run &
mvn -pl zipkin-server spring-boot:run &      # optional: tracing UI
```

To run jars instead, build with `mvn clean package` and use `java -jar`. The jar doesn't start Docker Compose, so start
the database yourself with `docker compose -f docker-compose.postgres.yml up -d --wait`. The three services then
find it through the defaults in their `application.yml`; override `POSTGRES_HOST`, `POSTGRES_USER` and `POSTGRES_PASSWORD` for
another database.

<a id="verify"></a>

## <span style="color:hsl(33,80%,58%)">3. ✅ <a name="h-03-verify"><img src="images/icons/heading/README/03-verify.svg" height="36" align="middle" alt="Verify"></a></span>

**1. Everyone is registered.** Open https://localhost:8761 (`admin` / `admin`). The browser warns about the private CA:
click through, or import `certs/out/ca.crt`. Within a few seconds of starting, the list shows `EUREKA-SERVER` (one
entry per node), `USER-SERVICE`, `ORDER-SERVICE`, `PRODUCT-SERVICE`, `GATEWAY-SERVICE`, `ADMIN-SERVER` and, if you
started it, `ZIPKIN-SERVER`. The other nodes, on 8762 and 8763, show the same list.

**2. The gateway finds them.** None of these commands names a backend port:

```bash
curl -u admin:admin http://localhost:8080/api/users
curl -u admin:admin http://localhost:8080/api/products/201
curl -u admin:admin http://localhost:8080/api/orders/101/with-user   # gateway → order-service → user-service
```

**3. The services answer directly too.** They speak HTTPS only, so `curl` must be told to trust the private CA:

```bash
export CURL_CA_BUNDLE=certs/out/ca.crt
curl -u admin:admin https://localhost:8081/api/users
curl https://localhost:8082/actuator/health          # public, no login
```

**4. The dashboards show the same picture.** https://localhost:8084 lists every instance except Zipkin, with its
health. With Zipkin running, http://localhost:9411 shows the `/with-user` request as one trace through three services.

<a id="logs-in-splunk"></a>
### <span style="color:hsl(100,80%,45%)">Logs in Splunk</span>

Every application except the Zipkin server writes its log to the console as text, and as JSON to its own file in the folder `logs`, for example `logs/admin-server.log`. Splunk can collect these files and make them searchable. The code doesn't know about Splunk.

Splunk starts only when you accept its [General Terms](https://www.splunk.com/en_us/legal/splunk-general-terms.html). If you do, copy `.env.example` to `.env` and remove the `#` before the two settings. Then:

```bash
docker compose up -d splunk        # the first start takes a minute or two
docker compose rm -sfv splunk      # stop it and delete what it has collected
```

Open http://localhost:8000 (`admin` / `observability`), choose "Search & Reporting" and search for `index=services`, or for one application with `index=services service=admin-server`. `index=services level=ERROR` shows only the errors.

Splunk reads the folder `logs` of this repo. `mvn spring-boot:run` always writes there; in all other cases, start the applications in the main folder of the repo, or set `LOG_DIR`. All `learning-*` projects use port 8000 for Splunk, so run it for one project at a time. [learning-observability](https://github.com/himnay/learning-observability#9-logs-in-splunk) explains how it works, and how it is done in production.

<a id="how-the-gateway-finds-services-via-eureka"></a>

## <span style="color:hsl(66,80%,50%)">4. 🔎 <a name="h-04-how-a-request-finds-its-service"><img src="images/icons/heading/README/04-how-a-request-finds-its-service.svg" height="36" align="middle" alt="How a request finds its service"></a></span>

**In one sentence:** every service keeps telling the registry where it is, every caller keeps a local copy of that
list, and a request only needs the name.

### In the background: register, renew, fetch

When `user-service` starts, it registers: "I am `USER-SERVICE`, at `https://127.0.0.1:8081`". From then on it sends a
**heartbeat** every 10 seconds to say it is still alive. If the heartbeats stop, the registry removes the entry, here
after 60 to 90 seconds.

The gateway is a client of the registry like any other. It downloads the whole list at startup, asks for the changes
every 30 seconds, and keeps the result in memory.

<img src="images/diagrams/readme-02-in-the-background-register-renew-fetch.jpg" width="1000" alt="In the background: register, renew, fetch">

### Per request: from the name to an instance

The gateway's routes contain a name where you would expect a host:

```yaml
routes:
  - id: user-service
    uri: lb://USER-SERVICE      # not https://host:port
    predicates:
      - Path=/api/users/**
```

`lb://` hands the name to **Spring Cloud LoadBalancer**. Its gateway filter,
[`ReactiveLoadBalancerClientFilter`][ReactiveLoadBalancerClientFilter], looks the name up in the local copy, picks one
instance and puts that instance's address into the URL. The registry isn't asked, so a request costs no extra network
call.

<img src="images/diagrams/readme-03-per-request-from-the-name-to-an-instance.jpg" width="1000" alt="Per request: from the name to an instance">

`order-service` does the same thing without the gateway. For `/api/orders/{id}/with-user` it calls
`https://USER-SERVICE/api/users/{id}` with a `RestClient` whose builder is marked [`@LoadBalanced`][LoadBalanced]. The
annotation adds the same lookup, from `order-service`'s own copy of the registry.

This is what makes an address change harmless. A service can come back on another port, and callers find it at their
next fetch without any configuration change. The price is that a copy can be out of date for a while:
[12.9](#faq-worst-case-detection) adds up how long.

<a id="virtual-ips-vip"></a>

### The name behind the lookup: the virtual IP (VIP)

Eureka calls the name in `lb://USER-SERVICE` a **virtual IP address**, or VIP. It isn't an IP address at all; it is a
label that a group of identical instances share, and callers look instances up by it.

Spring sets it to `spring.application.name`, so the VIP and the application name are the same here. Change it only if
callers should use a different name from the one on the dashboard:

```yaml
eureka:
  instance:
    virtual-host-name: custom-service-vip
    secure-virtual-host-name: secure-custom-service-vip
```

<a id="load-balancing"></a>

## <span style="color:hsl(341,80%,58%)">5. ⚖️ <a name="h-05-several-instances-of-one-service"><img src="images/icons/heading/README/05-several-instances-of-one-service.svg" height="36" align="middle" alt="Several instances of one service"></a></span>

Start a second `user-service` on another port:

```bash
mvn -pl user-service spring-boot:run -Dspring-boot.run.arguments=--server.port=8091
```

Both copies register under the same name, `USER-SERVICE`, each with its own **instance ID**. The lookup in the gateway
now returns two instances, and something has to choose. For `USER-SERVICE` that is
[`RoundRobinLoadBalancer`][RoundRobinLoadBalancer]: it takes them in turn, with no memory of who called before.

<img src="images/diagrams/readme-04-several-instances-of-one-service.jpg" width="1000" alt="Several instances of one service">

The gateway sets the strategy per service, to show more than one: round robin for `USER-SERVICE`, random for
`ORDER-SERVICE` and a custom "fewest requests in flight" for `PRODUCT-SERVICE`. The
[gateway README](gateway-service/README.md#lb-strategies) explains when each one is the better choice.

To see it happen, look at the registry entry, send a few requests, and compare how many each instance has served:

```bash
export CURL_CA_BUNDLE=certs/out/ca.crt
curl -u admin:admin https://localhost:8761/eureka/apps/USER-SERVICE      # two <instance> elements
for i in 1 2 3 4 5 6; do curl -s -o /dev/null -u admin:admin http://localhost:8080/api/users; done
curl -s -u admin:admin 'https://localhost:8081/actuator/metrics/http.server.requests?tag=uri:/api/users'
curl -s -u admin:admin 'https://localhost:8091/actuator/metrics/http.server.requests?tag=uri:/api/users'
```

The `COUNT` value grows by three on each. Give the gateway up to a minute to notice the new instance first.

<a id="security-and-sba-features"></a>

## <span style="color:hsl(0,80%,58%)">6. 🔐 <a name="h-06-passwords-who-may-log-in"><img src="images/icons/heading/README/06-passwords-who-may-log-in.svg" height="36" align="middle" alt="Passwords: who may log in"></a></span>

Every module is protected by HTTP Basic with one shared user, `admin` / `admin`. Set `ACTUATOR_USER` and
`ACTUATOR_PASSWORD` to change it, with the same values for every module, because the services also use it to log in to
each other:

<img src="images/tables/README/passwords-who-may-log-in.webp" width="700" alt="Table: Passwords: who may log in (you → gateway → service, order-service → user-service, any service → eureka-server, admin-server → any service)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Passwords: who may log in -->
| Call                               | Where the credentials come from                                                                                                            |
|------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------|
| you → gateway → service            | your `Authorization` header. The gateway checks it and passes it on unchanged, and the service checks it again                              |
| `order-service` → `user-service`   | `order-service`'s own configuration. `user-service` sees `order-service`'s login, not yours                                                |
| any service → `eureka-server`      | the registry URL, `https://admin:admin@localhost:8761/eureka/`                                                                             |
| `admin-server` → any service       | the registry. Each instance publishes `user.name` and `user.password` in its Eureka metadata, and `admin-server` reads them from there     |

</details>

A few paths need no login: `/actuator/health` and `/actuator/info` for probes, and Swagger UI with the API
descriptions. Each module lists its own under `app.security.public-paths` in `application.yml`.

`eureka-server`, `order-service` and `admin-server` also have a login form for browsers. The other three accept only
Basic.

> ⚠️ One password that opens everything, stored where every client can read it, is fine on a laptop and nowhere else.
> [12.10](#faq-shared-credentials-blast-radius) follows what one leak would cost and how to redesign it.

<a id="https"></a>

## <span style="color:hsl(45,80%,55%)">7. 🔒 <a name="h-07-certificates-which-service-is-calling"><img src="images/icons/heading/README/07-certificates-which-service-is-calling.svg" height="36" align="middle" alt="Certificates: which service is calling"></a></span>

The shared password says "someone who knows the password". It can't say **which service** is calling. For that, every
service has its own certificate, signed by a private CA that `certs/generate-certs.sh` creates. The subject names the
service: `CN=order-service,OU=learning-spring-cloud`.

Each side of a call shows its certificate to the other. That is **mutual TLS** (mTLS), and it happens in three steps:

1. The caller checks that the server's certificate comes from the private CA and matches the host in the URL.
2. The server asks for the caller's certificate and checks that it comes from the same CA.
3. A filter in the called service, `ClientCertificateSubjectFilter`, compares the caller's subject with a list of
   allowed ones. Anyone else gets `403`, even with the right password.

<img src="images/diagrams/readme-05-certificates-which-service-is-calling.jpg" width="875" alt="Certificates: which service is calling">

Who may call whom follows from the arrows in [section 1](#modules):

<img src="images/tables/README/who-may-call-whom-follows-from-the-arrows-in-secti.webp" width="700" alt="Table: Who may call whom follows from the arrows in section 1 (eureka-server, user-service, order-service, product-service, admin-server)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Who may call whom follows from the arrows in section 1 -->
| Called service                     | Certificates it accepts                              |
|------------------------------------|------------------------------------------------------|
| `eureka-server`                    | all six services                                     |
| `user-service`                     | `gateway-service`, `order-service`, `admin-server`   |
| `order-service`, `product-service` | `gateway-service`, `admin-server`                    |
| `admin-server`                     | itself                                               |

</details>

**A caller without a certificate is still let in**, and then has to log in as usual. Browsers and `curl` have none, and
neither has `zipkin-server`. The one exception is replication between registry nodes, where a certificate is required.

The gateway is different on the side facing you: it listens on plain HTTP, and uses its certificate only when it calls
the services behind it.

You can watch the filter decide. `product-service` accepts the gateway's certificate and refuses the one of
`order-service`, which has no business there:

```bash
export CURL_CA_BUNDLE=certs/out/ca.crt; C=certs/out
curl -u admin:admin --cert $C/gateway-service.crt --key $C/gateway-service.key https://127.0.0.1:8083/api/products   # 200
curl -u admin:admin --cert $C/order-service.crt --key $C/order-service.key https://127.0.0.1:8083/api/products       # 403
```

[docs/mutual-tls.md](docs/mutual-tls.md) shows how it is built: the ten steps from plain HTTP to mutual TLS, how
each client gets its certificate, and what the error messages mean.

<a id="spring-boot-admin"></a>

## <span style="color:hsl(203,80%,58%)">8. 🖥️ <a name="h-08-spring-boot-admin-looking-inside-a-running-service"><img src="images/icons/heading/README/08-spring-boot-admin-looking-inside-a-running-service.svg" height="36" align="middle" alt="Spring Boot Admin: looking inside a running service"></a></span>

The Eureka dashboard answers "what is registered, and is it up?". Spring Boot Admin (SBA), on https://localhost:8084,
answers the next question: "what is going on inside it?".

It has no list of services to maintain. `admin-server` reads the registry like the gateway does, so a service that
registers appears by itself. (`zipkin-server` is the exception: it registers its host name instead of a shared name, so
a lookup by name doesn't find it.)

`admin-server` then asks each instance for `/actuator/health` every 20 seconds, and fetches the rest when you open a
page: metrics, environment, threads, the log file. Some pages change the running service, such as the log level of a
package or the *Restart* button.

Each page needs a matching actuator endpoint in the service. The table in the next section shows the pairs, and the
[admin-server README](admin-server/README.md) explains the dashboard itself.

> ⚠️ To give the dashboard something to show, every service exposes sensitive endpoints behind the one shared login. A
> heap dump contains every secret the process holds, and `shutdown` does what it says. Outside local development, put
> actuator on a separate `management.server.port` that only `admin-server` can reach, and don't expose `heapdump`.

<a id="actuator-endpoints"></a>

## <span style="color:hsl(170,80%,58%)">9. 📡 <a name="h-09-actuator-endpoints"><img src="images/icons/heading/README/09-actuator-endpoints.svg" height="36" align="middle" alt="Actuator endpoints"></a></span>

An actuator endpoint is a URL under `/actuator` that reports on, or changes, the running application. By default Spring
Boot exposes only `health` over HTTP. Each module lists what it adds in `management.endpoints.web.exposure.include`.

"All" means the six Spring Boot modules. `zipkin-server` isn't one of them: it runs Zipkin's own server, without
Spring Boot Actuator.

<img src="images/tables/README/actuator-endpoints.webp" width="671" alt="Table: Actuator endpoints (health, info, metrics, env, refresh, configprops, beans, mappings, loggers, logfile, threaddump, heapdump, httpexchanges, auditevents, startup, sbom, quartz, shutdown, restart, jolokia, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Actuator endpoints -->
| Endpoint                   | What it shows or does                                         | Page in Spring Boot Admin | What makes it work here                                                           | Exposed by        |
|----------------------------|---------------------------------------------------------------|---------------------------|-----------------------------------------------------------------------------------|-------------------|
| `health`                   | up or down, with details and the liveness and readiness probes | Details                  | `show-details: always`, `probes.enabled: true`; order adds two checks of its own  | all, public       |
| `info`                     | app, Java, OS and process facts                               | Details                   | `info.app.*` and `management.info.*.enabled`                                      | all, public       |
| `metrics`                  | Micrometer metrics, one at a time                             | Details, Metrics          | on by default once exposed; order adds `orders.cache.refresh` and `orders.db.reads` | all             |
| `env`                      | configuration values and where they come from; `POST` changes one | Environment           | `management.endpoint.env.post.enabled: true` for the change                       | all               |
| `refresh`                  | re-reads the configuration (`POST`)                           | Environment               | Spring Cloud Context, `access: unrestricted`                                      | all               |
| `configprops`              | the `@ConfigurationProperties` beans                          | Configuration Properties  | on by default once exposed                                                        | all               |
| `beans`                    | all beans                                                     | Beans                     | on by default once exposed                                                        | all               |
| `mappings`                 | which URL runs which method                                   | Mappings                  | on by default once exposed                                                        | all               |
| `loggers`                  | log levels, changeable while running                          | Loggers                   | on by default once exposed                                                        | all               |
| `logfile`                  | the log file                                                  | Logfile                   | `logging.file.name`; without a file there is no endpoint                          | all               |
| `threaddump`               | what every thread is doing                                    | Threads                   | on by default once exposed                                                        | all               |
| `heapdump`                 | the whole memory as a file, secrets included                  | Heap Dump                 | `access: unrestricted`; off by default since Boot 3.5                              | all               |
| `httpexchanges`            | the last 100 requests and responses                           | HTTP Exchanges            | an `InMemoryHttpExchangeRepository` bean                                          | all               |
| `auditevents`              | logins and refused logins                                     | Audit Log                 | an `InMemoryAuditEventRepository` bean                                            | all               |
| `startup`                  | how long each startup step took                               | Startup                   | `BufferingApplicationStartup`, set in `main()`, so absent in tests                | all               |
| `sbom`                     | the libraries inside the jar                                  | SBOM                      | `cyclonedx-maven-plugin` in the root `pom.xml` writes the file during the build   | all               |
| `quartz`                   | Quartz jobs and triggers                                      | Quartz                    | a demo `HeartbeatJob` that logs a line every minute                               | all               |
| `shutdown`, `restart`      | stops or restarts the application (`POST`)                    | buttons on the instance   | `access: unrestricted`; `restart` comes from Spring Cloud Context                  | all               |
| `jolokia`                  | JMX over HTTP                                                 | JMX                       | `jolokia-support-springboot`, which needs the servlet stack                       | all but gateway and admin (WebFlux) |
| `caches`                   | caches, with a button to clear them                           | Caches                    | the Caffeine cache                                                                | order             |
| `scheduledtasks`           | `@Scheduled` methods                                          | Scheduled Tasks           | `OrderCacheRefresher`, every 5 minutes                                            | order             |
| `sessions`                 | login sessions                                                | Sessions                  | Spring Session in Postgres; log in at `/login` to create one                      | order             |
| `flyway`                   | database migrations                                           | Flyway                    | user and product migrate with Flyway too, but don't expose the endpoint           | order             |
| `gateway`                  | the routes and filters                                        | Gateway                   | Spring Cloud Gateway                                                              | gateway           |

</details>

The small badges in the application list come from Eureka metadata instead: `tags.environment` (set with `APP_ENV`) and
`tags.tier`.

Boot and Spring Cloud have more endpoints that no module exposes. Add the name to `exposure.include` to turn one on:

<img src="images/tables/README/endpoint-what-it-shows-or-does-needs.webp" width="700" alt="Table: Endpoint, What it shows or does, Needs (conditions, prometheus, serviceregistry, features, pause, resume, busrefresh, busenv, liquibase, integrationgraph)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Endpoint                                          | What it shows or does                                                        | Needs                                                                          |
|---------------------------------------------------|------------------------------------------------------------------------------|--------------------------------------------------------------------------------|
| `conditions`                                      | why each auto-configuration did or didn't apply                              | nothing                                                                        |
| `prometheus`                                      | all metrics in Prometheus format                                             | `micrometer-registry-prometheus`; here metrics are read through `metrics` only |
| `serviceregistry`                                 | this instance's status in the registry, changeable; useful in [12.13](#faq-zero-error-rolling-deploy) | a service registry                                    |
| `features`, `pause`, `resume`                     | Spring Cloud features in use; stop and start the context                     | Spring Cloud Commons and Context                                               |
| `busrefresh`, `busenv`                            | send a refresh or a changed value to every instance                          | Spring Cloud Bus                                                               |
| `liquibase`, `integrationgraph`                   | Liquibase changes; Spring Integration components                             | those libraries                                                                |

</details>

<a id="tests"></a>

## <span style="color:hsl(171,80%,58%)">10. 🧪 <a name="h-10-tests-and-build"><img src="images/icons/heading/README/10-tests-and-build.svg" height="36" align="middle" alt="Tests and build"></a></span>

```bash
mvn clean verify      # needs Docker for the databases of user-, order- and product-service
```

No test needs a running registry: the `test` profile switches the Eureka client off. There are two kinds:

- **`*Test` and `*Tests`** run without a server where possible. The controller tests start only the web layer
  ([`@WebMvcTest`][WebMvcTest] with [`MockMvc`][MockMvc]) and the filter tests need no Spring at all.
- **`*IT`** start the whole application on a random port and call it over HTTP, with a throwaway Postgres where the
  service has a database. Maven runs them later, in the `integration-test` phase.

`eureka-server`'s tests also start real registry nodes, and `EurekaTlsTests` does real TLS handshakes with and without a
certificate.

<a id="parent--bom-chain"></a>

### Where the versions come from

No module `pom.xml` but one contains a version number for a library. They inherit them all:

```text
super-pom 1.2.2                    parent: Spring Boot 4.1.2, Java 27
  │   imports learning-bom 3.1.1   versions of Spring Cloud, springdoc, Jolokia, …
  └── learning-spring-cloud        this repo's root pom
        ├── eureka-server, admin-server, gateway-service
        └── user-service, order-service, product-service

zipkin-server                      no parent: Spring Boot 3.5, because Zipkin's server needs it
```

So an upgrade happens in one place, `learning-bom`, and all six modules stay on versions that fit together (versions as
of 2026). `zipkin-server` declares its own, for the reason given in [its README](zipkin-server/README.md).

<a id="where-this-fits"></a>

## <span style="color:hsl(86,80%,58%)">11. 🗺️ <a name="h-11-where-this-fits-spring-cloud-netflix-oss-vs-kubernetes"><img src="images/icons/heading/README/11-where-this-fits-spring-cloud-netflix-oss-vs-kubernetes.svg" height="36" align="middle" alt="Where this fits: Spring Cloud/Netflix OSS vs Kubernetes"></a></span>

This repo solves discovery, load balancing and routing **inside the application**, with libraries. That is the Spring
Cloud and Netflix OSS column below. Kubernetes solves the same problems **in the platform**: a Service gives a group of
pods one name and spreads the traffic. That's why you meet Eureka far less often in teams that started on Kubernetes.
[12.14](#faq-migrate-to-kubernetes) plans a move from one to the other.

![Microservices concerns: Spring Cloud/Netflix OSS vs Kubernetes](docs/images/microservices-concerns-comparison.png)

<img src="images/tables/README/where-this-fits-spring-cloud-netflix-oss-vs-kubern.webp" width="860" alt="Table: Where this fits: Spring Cloud/Netflix OSS vs Kubernetes (Configuration Management, Service Discovery, Load Balancing, API Gateway, Service Security, Centralized Logging, Centralized Metrics, Distributed …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Where this fits: Spring Cloud/Netflix OSS vs Kubernetes -->
| Microservices Concern              | Spring Cloud & Netflix OSS              | Kubernetes                                         |
|------------------------------------|-----------------------------------------|----------------------------------------------------|
| Configuration Management           | Config Server, Consul, Netflix Archaius | Kubernetes ConfigMap & Secrets                     |
| Service Discovery                  | Netflix Eureka, Hashicorp Consul        | Kubernetes Service & Ingress Resources             |
| Load Balancing                     | Netflix Ribbon                          | Kubernetes Service                                 |
| API Gateway                        | Netflix Zuul                            | Kubernetes Service & Ingress Resources             |
| Service Security                   | Spring Cloud Security                   | —                                                  |
| Centralized Logging                | ELK Stack (LogStash)                    | EFK Stack (Fluentd)                                |
| Centralized Metrics                | Netflix Spectator & Atlas               | Heapster, Prometheus, Grafana                      |
| Distributed Tracing                | Spring Cloud Sleuth, Zipkin             | OpenTracing, Zipkin                                |
| Resilience & Fault Tolerance       | Netflix Hystrix, Turbine & Ribbon       | Kubernetes Health Check & resource isolation       |
| Auto Scaling & Self Healing        | —                                       | Kubernetes Health Check, Self Healing, Autoscaling |
| Packaging, Deployment & Scheduling | Spring Boot                             | Docker/Rkt, Kubernetes Scheduler & Deployment      |
| Job Management                     | Spring Batch                            | Kubernetes Jobs & Scheduled Jobs                   |
| Singleton Application              | Spring Cloud Cluster                    | Kubernetes Pods                                    |

</details>

<a id="faq"></a>

## <span style="color:hsl(308,80%,58%)">12. ❓ <a name="h-12-faq"><img src="images/icons/heading/README/12-faq.svg" height="36" align="middle" alt="FAQ"></a></span>

<a id="faq-port-change"></a>

**12.1 What happens if a service's port changes after a restart?**

Nothing has to be reconfigured, because the gateway's routes contain a name and not a port. There can be a short window
in which calls fail.

The port is part of the instance ID (`host:appName:port`), so the restarted service registers as a **new** instance
beside the old entry. What happens to the old entry depends on how the service stopped:

- **Clean shutdown:** the service removes its own entry.
- **Crash:** the entry stays until its lease expires, 60 to 90 seconds after the last heartbeat.

Until the gateway's copy catches up, it may still pick the old port. That call fails, and the client sees the error,
because the gateway has no retry filter.

> Why 60 seconds, when `lease-expiration-duration-in-seconds` is 30? `Lease.renew()` adds the duration once more by
> mistake, a known Eureka quirk, so a lease really lasts twice as long. The registry then looks for expired leases
> only every 30 seconds.

<a id="faq-load-balancing"></a>

**12.2 How does the gateway route calls when there are multiple instances of the same service (load balancing)?**

It looks up all instances that have the name, and a load balancer picks one of them for each request. Eureka keeps one
entry per instance ID, so three running copies are three entries under `USER-SERVICE`.

A [`ServiceInstanceListSupplier`][ServiceInstanceListSupplier] returns the instances with status `UP` from the
gateway's copy of the registry. The strategy set for that service then chooses, and for `USER-SERVICE` that is round
robin. The gateway doesn't check an instance's health before using it. `spring.cloud.loadbalancer.health-check` would
add that. [Section 5](#load-balancing) has the picture and a way to try it.

<a id="faq-gateway-cache"></a>

**12.3 Does every gateway call go through Eureka, or does the gateway cache service locations?**

It uses its own copy. The gateway talks to `eureka-server` on three occasions only: the full download at startup, the
changes every 30 seconds, and its own heartbeats.

So if the whole registry goes down, the gateway keeps routing with the last list it received. It can no longer learn
about instances that start or stop in the meantime.

<a id="faq-why-loadbalancer"></a>

**12.4 Why does `gateway-service` need Spring Cloud LoadBalancer at all if it already round-robins between instances?**

Because the gateway itself can't choose. What looks like "the gateway round-robins" is the LoadBalancer library at
work. The gateway's [`ReactiveLoadBalancerClientFilter`][ReactiveLoadBalancerClientFilter] only recognises `lb://` and
asks a [`ReactorServiceInstanceLoadBalancer`][ReactorServiceInstanceLoadBalancer] bean for an instance.

The two are separate because the library is useful without a gateway too. `order-service` uses the same one for its
direct call, as the next question shows. In `gateway-service` the library arrives with
`spring-cloud-starter-netflix-eureka-client`, so the `pom.xml` doesn't list it.

<a id="faq-order-calls-user"></a>

**12.5 `order-service` now calls `user-service` directly (`GET /api/orders/{id}/with-user`) — does that bypass Eureka,
since it skips the gateway?**

No, it skips **the gateway**, not Eureka. `UserClient` calls `https://USER-SERVICE/api/users/{id}`, and its
[`@LoadBalanced`][LoadBalanced] `RestClient` turns the name into an instance with `order-service`'s own copy of the
registry.

That also shows where load balancing belongs: in the module that **makes** the call. `user-service` needed no change.

If the user can't be fetched, the order is still worth returning. `UserClient.fetchUser` catches the failure, whether
the call went wrong or no instance is registered, logs a warning, and the response is `200` with `user: null`.

<a id="faq-eureka-ap"></a>

**12.6 Eureka is CAP-theorem AP (favors Availability + Partition tolerance over Consistency) — what does that actually
mean here, and what's the failure mode?**

It means the registry always answers, even if the answer is out of date. When nodes can't reach each other, a system
has to choose between refusing to answer (consistent) and answering with what it has (available). Eureka chose the
second.

You can see it in two places here:

- **Between nodes.** A service registers with one node, which copies the entry to the others afterwards, without
  waiting for them. If the nodes lose contact, each keeps serving its own list, and the lists drift apart.
- **In the callers.** The gateway's copy can still contain an instance that has just crashed.

So the failure mode is a call to an instance that is gone. For discovery that is the better deal. A failed call can be
tried again on another instance, but if the lookup itself refused to answer, no call would work at all. It is also why
clients list every node in `defaultZone`: when one is down, they use the next.

<a id="faq-self-preservation"></a>

**12.7 What does self-preservation protect against, and is turning it off ever wrong?**

It protects against throwing out healthy services because of a network problem. If many heartbeats stop at the same
moment, it is more likely that the registry lost its network than that all services died. So when renewals fall below a
share of what is expected, 85 % by default, Eureka stops removing entries.

With only a handful of services, 85 % is easy to miss: stopping two of them would freeze the list and leave dead entries
in it. `eureka-server` therefore uses **0.5 locally** and 0.85 in its `prod` profile.

Turning it off (`EUREKA_SELF_PRESERVATION=false`) removes dead instances promptly in every case, which is fine on one
machine. On a real network it is wrong: one short interruption can empty the registry, and every caller then finds no
instances of services that are running perfectly well.

<a id="faq-duplicate-instance-id"></a>

**12.8 Two `user-service` instances register with the same `instanceId` (e.g. identical `hostname:port` — common in
containers with the same internal hostname) — what happens?**

The second one **replaces** the first. The registry stores entries by instance ID, so it sees one instance where two
are running. All traffic goes to the one that registered last, and the other gets none, although it is healthy and its
own checks pass.

Here the ports differ, so the IDs do too. Where containers share a host name and a port, make the ID unique yourself:

```yaml
eureka:
  instance:
    instance-id: ${spring.application.name}:${random.value}
```

<a id="faq-worst-case-detection"></a>

**12.9 What's the worst-case time between an instance actually going down and the gateway noticing and routing around
it?**

About **three minutes** after a crash. Four delays add up, because each step works on its own clock:

<img src="images/tables/README/faq.webp" width="700" alt="Table: FAQ (the registry removes the entry: a lease of 2 × 30 s, plus the 30 s sweep (12.1), the registry's response cache still serves the old list (response-cache-update-interval-ms), the gateway fetches the …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: FAQ -->
| Step                                                                                             | Up to     |
|--------------------------------------------------------------------------------------------------|-----------|
| the registry removes the entry: a lease of 2 × 30 s, plus the 30 s sweep ([12.1](#faq-port-change)) | 90 s   |
| the registry's response cache still serves the old list (`response-cache-update-interval-ms`)    | 30 s      |
| the gateway fetches the changes (`registry-fetch-interval-seconds`)                              | 30 s      |
| the load balancer's own instance cache expires (`spring.cloud.loadbalancer.cache.ttl`)           | 35 s      |
| **together**                                                                                     | **185 s** |

</details>

After a clean shutdown the first row disappears, because the instance removes itself. About a minute and a half
remains, and [12.13](#faq-zero-error-rolling-deploy) deals with that.

Each interval can be shortened. The price is more traffic to the registry, from every client.

<a id="faq-shared-credentials-blast-radius"></a>

**12.10 🔥 Every module shares one `admin` user, the gateway forwards the caller's `Authorization` header as-is, and
the password sits in each instance's Eureka metadata — what is the blast radius of one leaked credential, and how
would you redesign it?**

**Everything.** One leaked password opens the registry, every API and every actuator, including `shutdown`, `restart`
and `heapdump`.

Three things make that so:

- **It leaks easily.** The password is in the metadata of every instance, and `GET /eureka/apps` returns the metadata
  to every client. That is how `admin-server` gets it, and anyone else who can read the registry gets it the same way.
- **It opens everything.** The same user guards `/api/**`, `/actuator/**` and `/eureka/**` in every module. With
  `POST /actuator/env` and `POST /actuator/refresh`, an attacker can even change the configuration of a running
  service, for example to point it at a registry of their own.
- **It hides who is calling.** `UserClient` logs in with `order-service`'s credentials, so `user-service` can't tell
  which user a request is for. Security people call `order-service` a *confused deputy*: it can be used to reach data
  its caller may not see. In the other direction, the user's own header travels unchanged through every hop, in clear
  text on the way to the gateway, which speaks plain HTTP.

The redesign separates the users, the services and the operators, who share one login today:

<img src="images/tables/README/concern-now-target.webp" width="700" alt="Table: Concern, Now, Target (End-user login, Service to service, Actuator, SBA to actuator, Transport)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Concern            | Now                                                                       | Target                                                                                                                    |
|--------------------|---------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------|
| End-user login     | Basic, forwarded to every service                                         | OAuth2/OIDC login at the gateway, which relays a token; each service checks signature, audience and expiry of the JWT     |
| Service to service | the shared password plus a certificate checked by subject ([section 7](#https)) | the certificate alone (`required-paths: ["/**"]`), or a client-credentials token with narrow scopes such as `users:read` |
| Actuator           | the same user; `shutdown` and `env` changes allowed                       | a separate port and network, its own credentials, and neither of those two outside development                            |
| SBA to actuator    | plaintext password in the registry                                        | `admin-server` keeps the credential itself (`spring.boot.admin.instance-auth.*` or a secret store)                        |
| Transport          | mTLS between services, plain HTTP at the gateway                          | TLS at the gateway too, and certificates from a mesh or cert-manager instead of a script                                  |

</details>

The rule to remember: registry metadata is for discovery, not for secrets. Assume every client can read all of it.

<a id="faq-slow-downstream-cascade"></a>

**12.11 🔥 `user-service` degrades to a 25 s p99 under load. What happens to `order-service` and the gateway, and why
doesn't the `user: null` fallback save you?**

`order-service` stops answering, even for requests that don't need a user. **Slow is worse than down.** When
`user-service` is down, the connection is refused within milliseconds and the fallback runs at once. When it is slow,
the fallback has to wait for the 30 s read timeout (`LoadBalancerConfig.boundedTimeouts()`), and each waiting request
holds a Tomcat thread.

Those threads run out quickly. Tomcat has 200 by default, and virtual threads aren't switched on here. At 25 s per
call, 200 / 25 = **8 requests per second** occupy all of them. From then on `/api/orders` and `/actuator/health` wait
in the same queue.

The effects spread from there:

- **The gateway** has no threads to run out of, because it is reactive. But it has no response timeout either, so it
  holds its connections as long as `order-service` does. Clients give up first and try again, which adds load.
- **The health check looks fine.** `UserServiceHealthIndicator` counts registered instances and doesn't measure speed.
  At the same time, liveness probes get stuck in the queue, and an orchestrator would restart instances that were only
  waiting.

What to change, in this order:

1. **Shorter timeouts, shrinking towards the back.** For example 5 s at the gateway and 1–2 s from `order-service` to
   `user-service`. Waiting 30 s for a client that left after 10 is wasted work.
2. **A circuit breaker** around `fetchUser` (Resilience4j, through Spring Cloud CircuitBreaker). After too many failed
   or slow calls it returns `user: null` immediately, without calling.
3. **A bulkhead**, a limit on simultaneous calls to `user-service`, so that one dependency can't take every thread.
   Virtual threads would remove the thread limit but not the pile-up behind it, so the bulkhead is still needed.
4. **Few retries.** At most one, on another instance, only for reads, with some random delay, and in one layer only.

Watch the p99 of `http.client.requests` for `USER-SERVICE`, busy Tomcat threads, 5xx from the gateway, and how often
the fallback runs. Today the fallback only writes a warning to the log; a counter would make it visible.

<a id="faq-primary-restclient-builder"></a>

**12.12 🔥 `order-service` defines two `RestClient.Builder` beans — a `@Primary` plain one and a `@LoadBalanced` one.
Delete the plain one: why does Eureka registration break, and what else silently changes?**

Because Eureka's own HTTP client would become load-balanced. Spring Cloud Netflix asks the context for "a
`RestClient.Builder`" and takes what it gets. If only the `@LoadBalanced` one is left, the call to
`https://localhost:8761/eureka/` treats `localhost` as a service name to look up.

That is a circle: finding `localhost` needs the registry, and reaching the registry needs `localhost`. Registration,
heartbeats and fetches all fail. `UserClient` then has no list to find `USER-SERVICE` in either.

The two beans keep the roles apart. `@LoadBalanced` works as a qualifier: only builders that carry it get the
name lookup, and `UserClient` asks for that one by putting the annotation on its constructor parameter. `@Primary`
makes everybody else get the plain one.

Two quieter details hang on the same configuration:

- **Tracing.** Only the `@LoadBalanced` builder has an `observationRegistry`. A `UserClient` built from another
  builder would send no `traceparent` header, and Zipkin would show `user-service` in a separate trace. In return, the
  plain builder keeps Eureka's heartbeats out of Zipkin.
- **Timeouts.** Both use `boundedTimeouts()`: 5 s to connect, 30 s to read. The JDK client waits forever by default,
  so a builder created elsewhere can hang a thread for good.

To catch this in review: a module that declares a `@LoadBalanced` builder must also keep a plain one, and an
integration test should check that the instance appears in `GET /eureka/apps`.

<a id="faq-zero-error-rolling-deploy"></a>

**12.13 🔥🔥 Design a zero-error rolling redeploy of `user-service` (3 instances) while traffic flows through the
gateway and through `order-service`'s direct `UserClient`. What fails today, and what sequence fixes it?**

Today every stopped instance keeps receiving requests for up to a minute and a half, because it leaves the registry
**last**. The fix is to turn that around: leave the registry first, wait until every caller has noticed, then stop.

**What happens on `SIGTERM` today** (checked against Spring Boot 4.1 and Spring Cloud Netflix 5.0, as of 2026):

1. The web server stops accepting requests and finishes the running ones, for up to 30 s
   (`server.shutdown: graceful`).
2. The web server stops.
3. Only now does the Eureka client remove the instance from the registry.
4. Callers find out after the registry's response cache (30 s), their own fetch (30 s) and the load balancer's cache
   (35 s), as added up in [12.9](#faq-worst-case-detection).

With three instances, a third of the calls go to a closed port during that time. The gateway returns those errors to
the client, since it has no `Retry` filter. `UserClient` turns them into `user: null`, which is worse in a way: the
response looks fine and the data is wrong.

**The sequence that works**, one instance at a time. The new instance starts before the old one stops, so there are
never fewer than three:

<img src="images/diagrams/readme-06-faq.jpg" width="1000" alt="FAQ">

**What has to change for that:**

- Expose the `serviceregistry` endpoint. No module does today.
- Set `eureka.client.healthcheck.enabled: true`, so that an instance whose health is `DOWN` isn't `UP` in the registry.
- Add one retry on another instance as a safety net, for reads only: a `Retry` filter in the gateway, and
  `spring.cloud.loadbalancer.retry.max-retries-on-next-service-instance` for `UserClient`. Check which retry library
  your version needs on the classpath.

The alternatives compare like this:

<img src="images/tables/README/the-alternatives-compare-like-this.webp" width="700" alt="Table: The alternatives compare like this (plain SIGTERM (today), retries only, out of service, wait, stop, plus a retry, shorter cache intervals)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: The alternatives compare like this -->
| Approach                                | Errors the client sees              | Extra time per instance | Cost                             |
|-----------------------------------------|-------------------------------------|-------------------------|----------------------------------|
| plain `SIGTERM` (today)                 | a third of the calls for about 1.5 min | none                 | none                             |
| retries only                            | mostly hidden, some requests slower | none                    | more load; not safe for `POST`   |
| out of service, wait, stop, plus a retry | almost none                        | about 100 s             | work in the deployment script    |
| shorter cache intervals                 | the same, for a shorter time        | a shorter wait          | more traffic to the registry     |

</details>

On Kubernetes the same idea is a `preStop` hook that marks the instance out of service and sleeps before `SIGTERM`
arrives. During a deployment, watch the gateway's 5xx rate per route and how often `user: null` is returned.

<a id="faq-migrate-to-kubernetes"></a>

**12.14 🔥🔥 You must move this stack onto Kubernetes without a big-bang cutover. Keep Eureka and the gateway, or
replace them — and how do you migrate service by service with rollback?**

Replace Eureka in the end, but not on the first day. The code depends on **names** (`lb://USER-SERVICE`,
`https://USER-SERVICE`) and not on Eureka, so another discovery backend is a change of dependency and configuration in
each module, not a rewrite.

Running Eureka inside the cluster for good is possible, but then two systems decide who is healthy: Kubernetes with
its readiness checks, and Eureka with its heartbeats. They will disagree during exactly the incidents you care about.

<img src="images/tables/README/option-how-for-against.webp" width="700" alt="Table: Option, How, For, Against (A. Eureka in the cluster, B. Spring Cloud Kubernetes discovery, C. Plain Service DNS)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Option                               | How                                                                | For                                                          | Against                                                                                              |
|--------------------------------------|--------------------------------------------------------------------|--------------------------------------------------------------|------------------------------------------------------------------------------------------------------|
| A. Eureka in the cluster             | a StatefulSet of 3, peers found through a headless Service         | no code change; VMs and pods share one registry              | two opinions on health; pod addresses must be reachable from the VMs; you still run Eureka           |
| B. Spring Cloud Kubernetes discovery | swap the Eureka client starter for the Kubernetes one              | `lb://` and `@LoadBalanced` keep working, and SBA can use it | needs permission to read Services and Endpoints; names become lowercase                              |
| C. Plain Service DNS                 | `https://user-service:8081`, no load balancer in the client        | no discovery library; only ready pods get traffic            | balances per connection, so a long-lived one sticks to a pod; no retry on the next instance; the certificates must list the Service names |

</details>

**The plan**, starting with the services that call no others, and with a way back at every step:

1. **Names.** Change `lb://USER-SERVICE` to `lb://user-service` while still on Eureka, which ignores case. Kubernetes
   Service names must be lowercase.
2. **Bridge.** Eureka stays the shared registry while services move one at a time. Spring Cloud's
   `CompositeDiscoveryClient` can ask several registries in order and return the first answer that isn't empty, so
   callers prefer Kubernetes and fall back to Eureka for services that haven't moved.
3. **Probes.** Point the Kubernetes probes at `/actuator/health/liveness` and `/readiness`, which are already on.
   Readiness then replaces the out-of-service steps of [12.13](#faq-zero-error-rolling-deploy). A short `preStop` sleep
   is still useful.
4. **Edge.** Keep the gateway, as a Deployment behind an Ingress or the Gateway API, while it does more than route:
   login, the combined Swagger UI, filters. Replace it with `HTTPRoute`s once only simple path rules are left.
5. **Operations.** `admin-server` switches to Kubernetes discovery, and the password moves into a Secret. In-memory
   Quartz jobs run once per replica. That is fine for the heartbeat demo and wrong for real jobs, which need a shared
   job store or a CronJob.
6. **Switch off.** Stop Eureka when the last caller outside the cluster is gone, which you can see in its traffic.

**Rollback** is a configuration change at each step: the order of the discovery clients, the DNS weight at the edge, or
starting the VMs again. That only holds while Eureka and the VM deployment still exist, so keep both to the end.

**The trade-off to say aloud:** option C is the simplest place to end up, but it gives up "try the next instance". Get
that back from a service mesh, or stay with option B.

<!-- Library classes mentioned above, linked to their source at the versions this project builds with. -->

[LoadBalanced]: https://github.com/spring-cloud/spring-cloud-commons/blob/v5.0.4/spring-cloud-commons/src/main/java/org/springframework/cloud/client/loadbalancer/LoadBalanced.java
[MockMvc]: https://github.com/spring-projects/spring-framework/blob/v7.0.9/spring-test/src/main/java/org/springframework/test/web/servlet/MockMvc.java
[ReactiveLoadBalancerClientFilter]: https://github.com/spring-cloud/spring-cloud-gateway/blob/v5.0.4/spring-cloud-gateway-server-webflux/src/main/java/org/springframework/cloud/gateway/filter/ReactiveLoadBalancerClientFilter.java
[ReactorServiceInstanceLoadBalancer]: https://github.com/spring-cloud/spring-cloud-commons/blob/v5.0.4/spring-cloud-loadbalancer/src/main/java/org/springframework/cloud/loadbalancer/core/ReactorServiceInstanceLoadBalancer.java
[RoundRobinLoadBalancer]: https://github.com/spring-cloud/spring-cloud-commons/blob/v5.0.4/spring-cloud-loadbalancer/src/main/java/org/springframework/cloud/loadbalancer/core/RoundRobinLoadBalancer.java
[ServiceInstanceListSupplier]: https://github.com/spring-cloud/spring-cloud-commons/blob/v5.0.4/spring-cloud-loadbalancer/src/main/java/org/springframework/cloud/loadbalancer/core/ServiceInstanceListSupplier.java
[WebMvcTest]: https://github.com/spring-projects/spring-boot/blob/v4.1.2/module/spring-boot-webmvc-test/src/main/java/org/springframework/boot/webmvc/test/autoconfigure/WebMvcTest.java
