# <span style="color:hsl(203,80%,58%)">Ways for Spring Boot Admin to call a service</span>

Spring Boot Admin (SBA) never waits for a service to report in. It **pulls**: `admin-server` asks each service for
`/actuator/health` every 20 seconds, and for everything else when you open a page. The browser talks only to
`admin-server`, never to the service.

For that, `admin-server` needs two answers: **where** is the service, and **how** do I log in to it? There are several
ways to give it each answer, and they can be combined freely. This page compares them, with `order-service` as the
example. The [admin-server README](../admin-server/README.md) explains the dashboard itself.

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/spring-boot-admin-connection/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🔎 [Where is the service?](#where)
2. 🔐 [How does SBA log in?](#login)

<a id="where"></a>

## <span style="color:hsl(66,80%,50%)">1. 🔎 <a name="h-01-where-is-the-service"><img src="images/icons/heading/spring-boot-admin-connection/01-where-is-the-service.svg" height="36" align="middle" alt="Where is the service?"></a></span>

<img src="images/tables/spring-boot-admin-connection/where-is-the-service.webp" width="700" alt="Table: Where is the service? (A1, A2, A3, A4)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Where is the service? -->
|    | Way                  | Who knows the address                           | Choose it when                         |
|----|----------------------|-------------------------------------------------|----------------------------------------|
| A1 | Eureka (used here)   | the registry; `admin-server` reads it           | there is a registry anyway             |
| A2 | SBA client           | the service tells `admin-server` at startup     | there is no registry                   |
| A3 | fixed list           | the configuration of `admin-server`             | the services hardly ever change        |
| A4 | Kubernetes           | the Kubernetes API                              | everything runs in a cluster           |

</details>

### A1. Eureka, the way this repo does it

The service needs nothing from SBA. It registers with Eureka, and `admin-server` turns every registered instance into
an entry on the dashboard.

```yaml
# order-service/src/main/resources/application.yml (shortened)
eureka:
  client:
    service-url:
      defaultZone: https://admin:admin@localhost:8761/eureka/,…    # one URL per registry node
  instance:
    secure-port-enabled: true          # SBA builds its URL from this entry, so it must be reachable
    ip-address: 127.0.0.1
    metadata-map:
      user.name: ${spring.security.user.name}         # the login SBA uses, see B1
      user.password: ${spring.security.user.password}
      tags.tier: backend                              # a badge in SBA
management:
  endpoints:
    web:
      exposure:
        include: health, info, env, metrics, loggers  # … whatever you want to see in SBA
```

If actuator isn't in its usual place, more metadata tells SBA where to look:

<img src="images/tables/spring-boot-admin-connection/if-actuator-isn-t-in-its-usual-place-more-metadata.webp" width="700" alt="Table: If actuator isn't in its usual place, more metadata tells SBA where to look (management.port, management.context-path, management.address, management.scheme, health.path)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: If actuator isn't in its usual place, more metadata tells SBA where to look -->
| Metadata key              | Set it when                                                                                           |
|---------------------------|-------------------------------------------------------------------------------------------------------|
| `management.port`         | actuator runs on its own `management.server.port` (Spring Cloud Netflix adds this one automatically)  |
| `management.context-path` | actuator isn't under `/actuator` (`management.endpoints.web.base-path`)                               |
| `management.address`      | actuator listens on a different host/IP than the app                                                  |
| `management.scheme`       | actuator uses another scheme than the app (e.g. `https`)                                              |
| `health.path`             | health isn't at `<context-path>/health`                                                               |

</details>

### A2. The SBA client

The service sends its own address to `admin-server` when it starts, and removes it when it stops.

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
          # service-base-url: http://order-service.example:8082   # override when the auto-detected URL is unreachable (NAT, containers)
          metadata:
            user.name: ${spring.security.user.name}       # credentials SBA sends BACK to order-service's actuator
            user.password: ${spring.security.user.password}
```

`admin-server` must accept `POST /instances` with Basic login and without a CSRF token. Don't combine this with Eureka,
or every service appears twice.

### A3. A fixed list

The service only needs a secured actuator. Address and login are in the configuration of `admin-server`:

```yaml
# admin-server/src/main/resources/application.yml
spring:
  cloud:
    discovery:
      client:
        simple:
          instances:
            order-service:
              - uri: https://localhost:8082
                metadata:
                  user.name: admin
                  user.password: admin
```

A service that is stopped stays on the list as `OFFLINE` until somebody edits the list.

### A4. Kubernetes

`admin-server` uses `spring-cloud-starter-kubernetes-client` instead of Eureka, and the service needs a Kubernetes
`Service`. If actuator has a port of its own, name that port `management`. Keys such as `user.name` and `tags.*` go into
the labels or annotations of the `Service`, from where Spring Cloud Kubernetes copies them into the metadata.

<a id="login"></a>

## <span style="color:hsl(0,80%,58%)">2. 🔐 <a name="h-02-how-does-sba-log-in"><img src="images/icons/heading/spring-boot-admin-connection/02-how-does-sba-log-in.svg" height="36" align="middle" alt="How does SBA log in?"></a></span>

<img src="images/tables/spring-boot-admin-connection/how-does-sba-log-in.webp" width="860" alt="Table: How does SBA log in? (B1, B2, B3, B4, B5, B6, B7)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: How does SBA log in? -->
| #  | Method                     | the service                                                                        | admin-server side                                                                                                                                   |
|----|----------------------------|-------------------------------------------------------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------|
| B1 | Basic, per-instance        | `httpBasic()` on actuator + metadata `user.name` / `user.password` (**used here**)  | `spring.boot.admin.instance-auth.enabled: true` (default)                                                                                           |
| B2 | Basic, per-service         | `httpBasic()` only, no credentials in metadata                                      | `spring.boot.admin.instance-auth.service-map.<registered-name>.user-name` / `.user-password`                                                        |
| B3 | Basic, one shared login    | `httpBasic()` only                                                                  | `spring.boot.admin.instance-auth.default-user-name` / `.default-password`                                                                           |
| B4 | OAuth2 bearer token        | `spring-boot-starter-oauth2-resource-server`, actuator requires e.g. `SCOPE_actuator` | `client_credentials` client + `InstanceExchangeFilterFunction`, see [admin-server Q7](../admin-server/README.md#qa-basic-ui-oauth-backend)           |
| B5 | Custom header / API key    | a filter that checks e.g. `X-Api-Key` on `/actuator/**`                             | a `ReactiveHttpHeadersProvider` (or `HttpHeadersProvider`) bean returning that header                                                               |
| B6 | mutual TLS (**used here too**, on top of B1) | `server.ssl.client-auth: want` + `ClientCertificateSubjectFilter` allow-listing `CN=admin-server`; registered https | `spring.http.clients.ssl.bundle` with a key store (admin-server's `service-identity` bundle) |
| B7 | network only (no auth)     | `permitAll()` on `/actuator/**`, ideally on an internal-only `management.server.port` | nothing                                                                                                                                      |

</details>

**B1, B2 and B3 are tried in that order:** first the metadata of the instance, then the entry for its service, then the
default. The keys may also be spelled `user-name` / `user-password` or `username` / `userpassword`.

**Credentials in metadata are visible** to everyone who can read the registry (`/eureka/apps`). With B2 and B3 they stay
in `admin-server`, and B4 removes shared passwords altogether.

**Buttons need CSRF switched off for actuator.** Refresh, Restart, Shutdown and the environment form send a `POST`
without a CSRF token, so the services don't ask for one under `/actuator/**`.

**Health works even with a wrong password,** because `/actuator/health` and `/actuator/info` are public here. The
instance looks fine on the dashboard, and only the other pages answer `401`.
