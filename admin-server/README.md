# <span style="color:hsl(201,80%,58%)">admin-server</span>

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/README/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🧩 [Overview](#overview)
2. 🚀 [Run and log in](#run-and-login)
3. 🔄 [Where the data on the dashboard comes from](#polling)
4. 🔐 [Security](#security)
5. 🔑 [Other ways to log in](#login-options)
6. 🔒 [HTTPS and mutual TLS](#https)
7. ⚙️ [Operations](#actuator-endpoints)
8. 🎨 [Changing the UI, and how it works inside](#ui-customization)
9. 🧪 [Tests](#tests)
10. 🛠️ [Gotchas and troubleshooting](#gotchas)
11. ❓ [Q&A](#qa)
    - 11.1 [Does Spring Boot Admin poll, or do the clients push?](#qa-sba-poll-or-push)
    - 11.2 [If we don't use Eureka, do we have to list each client in SBA?](#qa-without-eureka)
    - 11.3 [So without Eureka it's a push from the client?](#qa-push-without-eureka)
    - 11.4 [Does Eureka save SBA from calling every instance, by replacing those calls with one call to Eureka?](#qa-eureka-saves-calls)
    - 11.5 [Can we avoid `spring-boot-admin-starter-client` in every service and rely on Eureka alone?](#qa-eureka-only)
    - 11.6 [What are the `AuditEventRepository` and `HttpExchangeRepository` beans in `ActuatorConfig` for?](#qa-actuator-repositories)
    - 11.7 [Can we use Basic auth to log in to the SBA UI but OAuth2 towards the backend services?](#qa-basic-ui-oauth-backend)
    - 11.8 🔥 [`SecurityConfig` exempts `/instances/**` and `/actuator/**` from CSRF — what does a malicious page do with a logged-in SBA session, and how narrow should the exemption be?](#qa-csrf-exemption-scope)
    - 11.9 🔥 [Someone clicks Heap Dump on a production `order-service` in SBA — what happens to that instance, its callers and the data?](#qa-heapdump-click-production)
    - 11.10 🔥 [Why is SBA a weak primary alerting system, even after you add a notifier?](#qa-sba-as-alerting)
    - 11.11 🔥🔥 [Run admin-server as two instances behind a load balancer — what breaks with this module's in-memory state, and is HA worth it at all?](#qa-sba-high-availability)
    - 11.12 🔥🔥 [SBA suddenly shows the three Postgres-backed services OFFLINE, while Eureka shows them UP and the gateway serves traffic — debug it](#qa-mass-offline-debug)

The dashboard of this repo. [Spring Boot Admin](https://github.com/codecentric/spring-boot-admin) (SBA) shows the
health, metrics, logs, configuration and much more of every running instance, and has buttons to act on them: change a
log level, refresh the configuration, restart, shut down.

<a id="overview"></a>

## <span style="color:hsl(288,80%,58%)">1. 🧩 <a name="h-01-overview"><img src="images/icons/heading/README/01-overview.svg" height="36" align="middle" alt="Overview"></a></span>

Everything on the dashboard comes from the actuator endpoints that Spring Boot services have anyway. SBA collects them
and draws them. It only watches: no user request passes through it, and when it is down, the services don't notice.

**The services know nothing about it.** `admin-server` reads the list of instances from Eureka, like the gateway does.
Whatever registers appears on the dashboard, including the registry nodes and `admin-server` itself. Only Zipkin is
missing ([why](#gotchas)).

**The code is small.** [`AdminServerApplication`](src/main/java/com/learning/discovery/admin/AdminServerApplication.java)
has the annotation `@EnableAdminServer`, and that is the whole dashboard. The rest of the module is about
[security](#security). Because the SBA 4 server runs on WebFlux and Netty instead of Tomcat, all of it uses the reactive
classes of Spring Security.

<img src="images/tables/README/overview.webp" width="700" alt="Table: Overview (spring-boot-admin-starter-server, spring-cloud-starter-netflix-eureka-client, spring-boot-starter-security, spring-boot-starter-actuator, spring-boot-starter-quartz)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Overview -->
| Dependency in [pom.xml](pom.xml)                | For                                                              |
|-------------------------------------------------|------------------------------------------------------------------|
| `spring-boot-admin-starter-server`              | the server and the UI                                            |
| `spring-cloud-starter-netflix-eureka-client`    | finding the instances, and registering itself                    |
| `spring-boot-starter-security`                  | the login                                                        |
| `spring-boot-starter-actuator`, `spring-boot-starter-quartz` | its own endpoints, and a demo job for the Quartz page |

</details>

Spring Boot Admin 4.1.5 with Spring Boot 4.1.2 and Spring Cloud 2025.1.4 (as of 2026);
[the parent sets the versions](../README.md#parent--bom-chain).

<a id="run-and-login"></a>

## <span style="color:hsl(66,80%,50%)">2. 🚀 <a name="h-02-run-and-log-in"><img src="images/icons/heading/README/02-run-and-log-in.svg" height="36" align="middle" alt="Run and log in"></a></span>

Start the registry first. Without it the dashboard works but stays empty. From the repo root:

```bash
mvn -pl eureka-server spring-boot:run -Dspring-boot.run.profiles=peer1 &
mvn -pl admin-server spring-boot:run
```

Open https://localhost:8084 and log in with `admin` / `admin`. The browser warns about the certificate, unless you have
imported `certs/out/ca.crt`. Give new instances half a minute to appear.

To use another login, set `ACTUATOR_USER` and `ACTUATOR_PASSWORD`, with the same values for **every** module. The one
user is used for this page, for the registry, and for each service's actuator.

<a id="polling"></a>

## <span style="color:hsl(186,80%,50%)">3. 🔄 <a name="h-03-where-the-data-on-the-dashboard-comes-from"><img src="images/icons/heading/README/03-where-the-data-on-the-dashboard-comes-from.svg" height="36" align="middle" alt="Where the data on the dashboard comes from"></a></span>

SBA always asks; no service ever reports to it. It asks in three rhythms:

<img src="images/diagrams/readme-01-where-the-data-on-the-dashboard-comes-from.jpg" width="1000" alt="Where the data on the dashboard comes from">

1. **Which instances exist?** The Eureka client of `admin-server` fetches the registry every 30 seconds
   (`eureka.client.registry-fetch-interval-seconds`). The registry has a cache of its own, so a new instance can take a
   little longer to appear.
2. **How are they?** Every 20 seconds SBA asks each instance for its health, and every 2 minutes for its info. This goes
   on even if nobody is looking. The browser needs no timer for it, because `admin-server` pushes each change to it.
3. **What about this one in detail?** Metrics, threads, log file and the rest are fetched only while somebody has the
   page open, every 1 to 2.5 seconds. The browser asks `admin-server`, which passes the request on. It never talks to a
   service itself.

**The three states.** `UP` and `DOWN` are what the service answered. An error status such as `403` counts as `DOWN` too.
`OFFLINE` means there was no answer at all.

### Changing the rhythm

This module uses the defaults. The settings for the second rhythm are under `spring.boot.admin.monitor`.

The defaults say 10 seconds and 1 minute, but in practice it takes twice as long. SBA skips an instance whose last result
is still within its **lifetime**, and with equal values the last result is always a few milliseconds too young
([measured](docs/sba-internals.md#sba-internals-4)). If you want the interval you set, make the lifetime a little shorter.

<img src="images/tables/README/changing-the-rhythm.webp" width="860" alt="Table: Changing the rhythm (spring.boot.admin.monitor.status-interval, spring.boot.admin.monitor.status-lifetime, spring.boot.admin.monitor.status-max-backoff, spring.boot.admin.monitor.info-interval, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Changing the rhythm -->
| Property                                       | Default | Meaning                                                                      |
|------------------------------------------------|---------|------------------------------------------------------------------------------|
| `spring.boot.admin.monitor.status-interval`    | 10 s    | How often SBA looks for instances to check; must be over 1 s                  |
| `spring.boot.admin.monitor.status-lifetime`    | 10 s    | How long a result counts as fresh and isn't asked for again; keep it below the interval |
| `spring.boot.admin.monitor.status-max-backoff` | 60 s    | Longest pause if the checking loop itself fails. It does not slow down the checks of an instance that is down |
| `spring.boot.admin.monitor.info-interval`      | 1 min   | The same as `status-interval`, for info                                      |
| `spring.boot.admin.monitor.info-lifetime`      | 1 min   | Same as status-lifetime, for info                                            |
| `spring.boot.admin.monitor.info-max-backoff`   | 10 min  | The same as `status-max-backoff`, for info                                   |
| `spring.boot.admin.monitor.default-timeout`    | 10 s    | Per-request timeout; `monitor.timeout.<endpoint>` overrides one endpoint      |
| `spring.boot.admin.monitor.default-retries`    | 0       | Retries per request; `monitor.retries.<endpoint>` overrides one endpoint      |

</details>

Those for the third are `spring.boot.admin.ui.poll-timer.*`
([list](docs/sba-ui-customization.md#ui-customization-2)). For example:

```yaml
spring:
  boot:
    admin:
      monitor:
        status-interval: 30s     # fewer health calls to every instance
        status-lifetime: 25s     # shorter than the interval, or only every second check runs
        timeout:
          health: 3s             # fail fast instead of the 10 s default
      ui:
        poll-timer:
          memory: 5000           # slower detail views
          threads: 5000
```

<img src="images/tables/README/change-you-gain-you-pay.webp" width="700" alt="Table: Change, You gain, You pay (Longer status-interval, Shorter status-interval, Shorter timeout.health, Longer ui.poll-timer.*, Shorter fetch interval)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Change                       | You gain                                                   | You pay                                                                                        |
|------------------------------|------------------------------------------------------------|------------------------------------------------------------------------------------------------|
| Longer `status-interval`     | Fewer `/actuator/health` calls, which run every indicator (`db`, `ordersCache`…) | DOWN/OFFLINE shows, and notifies, later ([Q10](#qa-sba-as-alerting))                     |
| Shorter `status-interval`    | Faster detection                                           | N instances ÷ interval health calls; slow indicators can pile up ([Q12](#qa-mass-offline-debug)) |
| Shorter `timeout.health`     | Hung instances go OFFLINE sooner                           | A slow-but-alive DB indicator flips instances to OFFLINE                                        |
| Longer `ui.poll-timer.*`     | Less load from open tabs                                   | Charts update less smoothly; cost only exists while someone has a view open                     |
| Shorter fetch interval       | New instances appear sooner                                | More registry fetches from eureka-server (deltas, cheap)                                        |

</details>

**How long until a hanging instance is noticed?** With the defaults up to 30 seconds: it hangs right after a check, the
next one starts 20 seconds later, and gives up after another 9 (one second less than the interval).

<a id="security"></a>

## <span style="color:hsl(31,80%,58%)">4. 🔐 <a name="h-04-security"><img src="images/icons/heading/README/04-security.svg" height="36" align="middle" alt="Security"></a></span>

There are two logins, and they have nothing to do with each other: a person logs in to the dashboard, and the
dashboard logs in to each service. The first is in
[`SecurityConfig`](src/main/java/com/learning/discovery/admin/config/SecurityConfig.java).

### A person logs in

<img src="images/diagrams/readme-02-a-person-logs-in.jpg" width="814" alt="A person logs in">

Programs can use HTTP Basic instead, and get a `401` where a browser is sent to the login page. Public are only the
login page with its styles (`/login`, `/assets/**`, `/variables.css`), health, info and the error page.

There is no "remember me". The reactive Spring Security doesn't have it, so
`spring.boot.admin.ui.remember-me-enabled: false` hides the checkbox.

<a id="csrf"></a>

### The CSRF token needs help on WebFlux

A browser sends its session cookie with every request, even one that another website started. The **CSRF token** is the
proof that the request came from our own page: it is in a cookie, and the page's JavaScript copies it into a header,
which a foreign site can't do.

With a servlet application Spring does all of this by itself. On WebFlux three pieces are missing, and each of them
breaks the login or the buttons:

<img src="images/tables/README/the-csrf-token-needs-help-on-webflux.webp" width="700" alt="Table: The CSRF token needs help on WebFlux (csrfCookieWebFilter, CsrfControllerAdvice, ServerCsrfTokenRequestAttributeHandler)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: The CSRF token needs help on WebFlux -->
| Piece                                                          | Without it                                                                     |
|----------------------------------------------------------------|--------------------------------------------------------------------------------|
| `csrfCookieWebFilter`                                          | nobody asks for the token, so the cookie `XSRF-TOKEN` is never written         |
| [`CsrfControllerAdvice`](src/main/java/com/learning/discovery/admin/config/CsrfControllerAdvice.java) | the login page has no token in its form, and logging in gives `403` |
| `ServerCsrfTokenRequestAttributeHandler`                       | Spring expects a masked token, but the UI sends the plain value of the cookie |

</details>

Two paths are exempt: `/actuator/**`, for programs, and `/instances/**`, where SBA clients would register themselves. The
second one is wider than it has to be, as [Q8](#qa-csrf-exemption-scope) shows.

<a id="login-audit"></a>

### Logins are written to the audit log

The reactive Spring Security doesn't report logins either. `SecurityConfig.auditing(…)` wraps the login check and
publishes an event for each success and failure. They appear on SBA's *Audit Log* page of `ADMIN-SERVER`.

<a id="sba-to-services"></a>

### SBA logs in to each service

Only health and info are public in the services. For everything else SBA sends HTTP Basic, with the login it finds in the
instance's Eureka metadata (`user.name`, `user.password`). If there is none, it uses the default from
`spring.boot.admin.instance-auth`. In addition it shows [its certificate](#https).

[Ways for Spring Boot Admin to call a service](../docs/spring-boot-admin-connection.md) compares this with the
alternatives. For production, use OAuth2 client credentials, so that no password sits in the registry
([Q7](#qa-basic-ui-oauth-backend)).

<a id="login-options"></a>

## <span style="color:hsl(84,80%,58%)">5. 🔑 <a name="h-05-other-ways-to-log-in"><img src="images/icons/heading/README/05-other-ways-to-log-in.svg" height="36" align="middle" alt="Other ways to log in"></a></span>

One shared user is enough for a demo, but not if you want to know who pressed *Shutdown*. The options, all in their
reactive variant:

<img src="images/tables/README/other-ways-to-log-in.webp" width="843" alt="Table: Other ways to log in (In-memory single user (current), Multiple in-memory users, Database users, LDAP / Active Directory, OAuth2 / OIDC login, SAML2, X.509 client certificates (mTLS), Remember-me)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Other ways to log in -->
| Option                                | How on WebFlux                                                                                                                                                                          | Notes                                                                                                                                             |
|---------------------------------------|-----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------------------------------------|
| ***In-memory single user (current)*** | Boot's default from `spring.security.user.*`                                                                                                                                            | fine for a demo; one shared password, no per-person audit                                                                                         |
| Multiple in-memory users              | `MapReactiveUserDetailsService` bean with `User.withUsername(..).password(bcryptEncoder.encode(..))` + a `PasswordEncoder` bean (`BCryptPasswordEncoder` / `DelegatingPasswordEncoder`) | still in config, but gives per-person audit events and roles                                                                                      |
| Database users                        | custom `ReactiveUserDetailsService` backed by R2DBC (`spring-boot-starter-data-r2dbc`)                                                                                                  | stay fully non-blocking; JPA/JDBC would block the event loop                                                                                      |
| LDAP / Active Directory               | `ReactiveAuthenticationManagerAdapter` wrapping a blocking `LdapAuthenticationProvider` / `ActiveDirectoryLdapAuthenticationProvider`                                                   | ***blocking caveat***: the adapter runs it on `Schedulers.boundedElastic()`. That works, but it isn't truly reactive                              |
| ***OAuth2 / OIDC login***             | `spring-boot-starter-oauth2-client` + `http.oauth2Login(...)`; IdP: Keycloak, Okta, Microsoft Entra ID, Google, GitHub (GitHub is OAuth2 only, no OIDC)                                 | ***recommended for production***: SSO, MFA and group→role mapping are handled by the IdP. SBA's own `/login` page is replaced by the IdP redirect |
| SAML2                                 | `saml2Login()` exists for ***servlet only***                                                                                                                                            | ***not available on WebFlux***. Use OIDC, or put a SAML-capable proxy in front                                                                    |
| X.509 client certificates (mTLS)      | `server.ssl.client-auth=need` + `http.x509(...)`                                                                                                                                        | good for machine access or locked-down admin networks; awkward in browsers                                                                        |
| Remember-me                           | —                                                                                                                                                                                       | ***not on WebFlux*** (no reactive `rememberMe()`); use longer session timeouts or IdP SSO instead                                                 |

</details>

For production, choose OIDC. Single sign-on, a second factor and roles then come from the identity provider.

<a id="https"></a>

## <span style="color:hsl(45,80%,55%)">6. 🔒 <a name="h-06-https-and-mutual-tls"><img src="images/icons/heading/README/06-https-and-mutual-tls.svg" height="36" align="middle" alt="HTTPS and mutual TLS"></a></span>

The [root README](../README.md#https) explains the certificates. `admin-server` uses its own,
`CN=admin-server,OU=learning-spring-cloud`, in three places:

<img src="images/tables/README/https-and-mutual-tls.webp" width="700" alt="Table: HTTPS and mutual TLS (browser → dashboard, admin-server → registry, admin-server → each service)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: HTTPS and mutual TLS -->
| Connection                          | Configured by                                                                                                                       |
|-------------------------------------|-------------------------------------------------------------------------------------------------------------------------------------|
| browser → dashboard                 | `server.ssl.bundle` in [application.yml](src/main/resources/application.yml)                                                        |
| `admin-server` → registry           | [`EurekaClientTlsConfig`](src/main/java/com/learning/discovery/admin/config/EurekaClientTlsConfig.java)                               |
| `admin-server` → each service       | `spring.http.clients.ssl.bundle` in `application.yml`                                                                               |

</details>

**One property is enough for the third,** because SBA builds its HTTP client from Spring Boot's `WebClient.Builder`, and
Boot applies the bundle to it. Health checks and all pages of the UI go through that client.

**The scheme comes from Eureka.** A service that registers with `secure-port-enabled: true` gets an `https://` health URL
on the dashboard. The gateway registers without it and is called over `http://`.

**Who may call `admin-server`.** Only the certificate of `admin-server` itself, because it also watches itself. Any other
one gets `403`. Browsers have none and see the login page. The
[filter](src/main/java/com/learning/discovery/admin/config/ClientCertificateSubjectFilter.java) is a `WebFilter` here; in
the other services it is a servlet filter.

**Only our own CA is trusted.** To watch a service with a public certificate, add its CA to `truststore.p12`.

<a id="actuator-endpoints"></a>

## <span style="color:hsl(201,80%,58%)">7. ⚙️ <a name="h-07-operations"><img src="images/icons/heading/README/07-operations.svg" height="36" align="middle" alt="Operations"></a></span>

`admin-server` has the same actuator endpoints as the other modules ([list](../README.md#actuator-endpoints)), except
`jolokia`, which needs a servlet container.

Two pages need a bean, because Spring Boot doesn't create a store for them:
[`ActuatorConfig`](src/main/java/com/learning/discovery/admin/config/ActuatorConfig.java) has one for *Audit Log* and one
for *HTTP Exchanges* ([Q6](#qa-actuator-repositories)).

<a id="quartz"></a>
<a id="logging"></a>

[`HeartbeatJob`](src/main/java/com/learning/discovery/admin/job/HeartbeatJob.java) logs a line every minute, to give the
*Quartz* page something to show. The log goes to `logs/admin-server.log` in the repo root. Setting
a log file is also what makes the *Logfile* page appear.

<a id="ui-customization"></a>
<a id="sba-internals"></a>

## <span style="color:hsl(320,70%,60%)">8. 🎨 <a name="h-08-changing-the-ui-and-how-it-works-inside"><img src="images/icons/heading/README/08-changing-the-ui-and-how-it-works-inside.svg" height="36" align="middle" alt="Changing the UI, and how it works inside"></a></span>

You can give the dashboard another title, logo and colours, hide pages or add links with a few properties, and add pages
of your own with a little JavaScript. [Customizing the Spring Boot Admin UI](docs/sba-ui-customization.md) shows how.

[Spring Boot Admin internals](docs/sba-internals.md) follows an instance from the registry to the dashboard, through the
classes of SBA.

<a id="tests"></a>

## <span style="color:hsl(311,80%,58%)">9. 🧪 <a name="h-09-tests"><img src="images/icons/heading/README/09-tests.svg" height="36" align="middle" alt="Tests"></a></span>

```bash
mvn -pl admin-server verify      # needs neither Docker nor a registry
```

**[`AdminServerApplicationIT`](src/test/java/com/learning/discovery/admin/AdminServerApplicationIT.java)** starts the
whole server, with the Eureka client switched off in
[application-test.yml](src/test/resources/application-test.yml):

<img src="images/tables/README/tests.webp" width="860" alt="Table: Tests (healthEndpointReportsUpWithoutCredentials, uiRootWithoutLoginRedirectsToLoginPage, apiWithoutCredentialsIsUnauthorized, loginPageIsPublicAndCarriesCsrfToken, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Tests -->
| Test                                              | What it checks                                                                                                                                                     |
|---------------------------------------------------|--------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| `healthEndpointReportsUpWithoutCredentials`       | `GET /actuator/health` without credentials → `200`, `status=UP` (permitAll)                                                                                        |
| `uiRootWithoutLoginRedirectsToLoginPage`          | `GET /` with `Accept: text/html` → `302` to `/login` (form login entry point)                                                                                      |
| `apiWithoutCredentialsIsUnauthorized`             | `GET /applications` with `Accept: application/json` → `401` (Basic entry point)                                                                                    |
| `loginPageIsPublicAndCarriesCsrfToken`            | `GET /login` → `200`, an `XSRF-TOKEN` cookie is set, and the HTML contains `"parameterName":"_csrf"` (proves `csrfCookieWebFilter` + `CsrfControllerAdvice`)       |
| `formLoginWithCsrfTokenRedirectsToUiAndIsAudited` | POST `/login` with cookie + `_csrf` → `302` to `/`; then `/actuator/auditevents?type=AUTHENTICATION_SUCCESS` shows principal `admin` (proves the auditing wrapper) |
| `formLoginWithoutCsrfTokenIsForbidden`            | POST `/login` with no token → `403`                                                                                                                                |
| `quartzHeartbeatJobIsRegistered`                  | `GET /actuator/quartz/jobs/demo/heartbeatJob` → `200`, `name=heartbeatJob`                                                                                         |

</details>

**[`ClientCertificateSubjectFilterTests`](src/test/java/com/learning/discovery/admin/config/ClientCertificateSubjectFilterTests.java)**
check who may call: an allowed certificate, a wrong one, and none.

<a id="gotchas"></a>

## <span style="color:hsl(46,80%,58%)">10. 🛠️ <a name="h-10-gotchas-and-troubleshooting"><img src="images/icons/heading/README/10-gotchas-and-troubleshooting.svg" height="36" align="middle" alt="Gotchas and troubleshooting"></a></span>

<img src="images/tables/README/gotchas-and-troubleshooting.webp" width="671" alt="Table: Gotchas and troubleshooting (Dashboard is empty, Instance shows OFFLINE, Instance is DOWN with status 403, Instance is UP, but its pages show 401, ZIPKIN-SERVER is in Eureka but not here, Instance UP but many …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Gotchas and troubleshooting -->
| Symptom                                               | Likely cause                                                                      | Fix                                                                                                                                                                                      |
|-------------------------------------------------------|-----------------------------------------------------------------------------------|------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| ***Dashboard is empty***                              | eureka-server not running or not reachable, or wrong credentials in `defaultZone` | start `eureka-server` first; check `ACTUATOR_USER`/`ACTUATOR_PASSWORD` match; wait ~30s for the registry fetch                                                                           |
| ***Instance shows `OFFLINE`***                        | SBA can't reach the registered address, doesn't trust its certificate, or gets no answer in time | open the registered health URL yourself; look for `PKIX path building failed` or `No subject alternative names` in the log of admin-server |
| Instance is `DOWN` with status 403                    | the service doesn't allow the certificate of admin-server                         | add `CN=admin-server,OU=learning-spring-cloud` to its `allowed-subjects` |
| Instance is `UP`, but its pages show `401`            | the login in its metadata is wrong; health is public, so it still looks fine      | `metadata-map.user.name` / `user.password` must match that service's `spring.security.user` |
| `ZIPKIN-SERVER` is in Eureka but not here             | it registers its host name instead of its service name as the name to look it up by ([zipkin-server](../zipkin-server/README.md)) | nothing; watch Zipkin through its own `/health` |
| Instance `UP` but many views missing                  | endpoint not exposed on that service                                              | add it to that service's `management.endpoints.web.exposure.include`                                                                                                                     |
| ***Login returns 403***                               | CSRF token missing: the cookie is blocked, or `CsrfControllerAdvice` was removed  | allow cookies for `localhost:8084`; keep the advice and `csrfCookieWebFilter`                                                                                                            |
| Login page loops back to `/login`                     | wrong password (check the Audit Log for `AUTHENTICATION_FAILURE`)                 | use the env-var credentials                                                                                                                                                              |
| curl to the API gets `401` instead of a redirect      | expected: non-HTML requests get the Basic challenge                               | `curl --cacert certs/out/ca.crt -u admin:admin https://localhost:8084/applications`                                                                                                                                 |
| Logfile view says not found                           | no `logging.file.name`, or the file was deleted                                   | keep the property; the file is recreated on the next log line                                                                                                                            |
| SBOM view empty                                       | app started without a Maven build that ran CycloneDX                              | `mvn -pl admin-server package` once                                                                                                                                                      |
| Restarted eureka-server, instances vanish             | registry is in-memory; clients re-register on their next heartbeat (~10s)         | ***restart order: eureka-server first***, then the services, then admin-server; or just wait                                                                                             |
| "Restart" on admin-server itself drops the UI session | the context restarts, and so does the in-memory session store                     | log in again                                                                                                                                                                             |

</details>

<a id="qa"></a>

## <span style="color:hsl(0,80%,58%)">11. ❓ <a name="h-11-q-a"><img src="images/icons/heading/README/11-q-a.svg" height="36" align="middle" alt="Q&amp;A"></a></span>

<a id="qa-sba-poll-or-push"></a>

**Q1. Does Spring Boot Admin poll, or do the clients push?**

- ***SBA polls.*** In this repo nothing is pushed to SBA at all.
- Two separate steps:

<img src="images/tables/README/two-separate-steps.webp" width="700" alt="Table: Two separate steps (Finding instances (registration), Status, info, metrics)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Two separate steps -->
| Step                                 | Push or pull                                     | In this repo                                                               |
|--------------------------------------|--------------------------------------------------|----------------------------------------------------------------------------|
| **Finding instances** (registration) | either SBA-client **push** or **discovery pull** | **pull from Eureka** — services have no `spring-boot-admin-starter-client` |
| **Status, info, metrics**            | **always pull** by the SBA server                | SBA calls each service's `/actuator/...`                                   |

</details>

- ***Discovery*** — admin-server is a Eureka client; each registry refresh (`registry-fetch-interval-seconds`, default
  30 s) adds new instances and drops removed ones.
- ***What the server polls*** (as of SBA 4.1, 2026):

<img src="images/tables/README/what-the-server-polls-as-of-sba-4-1-2026.webp" width="700" alt="Table: What the server polls (as of SBA 4.1, 2026) (Status (UP/DOWN/OFFLINE), Info panel, Request timeout)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: What the server polls (as of SBA 4.1, 2026) -->
| What                     | Endpoint           | Default | Property                                    |
|--------------------------|--------------------|---------|---------------------------------------------|
| Status (UP/DOWN/OFFLINE) | `/actuator/health` | 10 s, in practice 20 s ([why](#polling)) | `spring.boot.admin.monitor.status-interval` |
| Info panel               | `/actuator/info`   | 1 min, in practice 2 min | `spring.boot.admin.monitor.info-interval`   |
| Request timeout          | —                  | 10 s    | `spring.boot.admin.monitor.default-timeout` |

</details>

- ***Failing instances are polled just as often*** — `status-max-backoff` is only about failures of the polling loop itself.
- ***OFFLINE ≠ DOWN*** — OFFLINE: no answer from `/actuator/health` (process dead, network, TLS, timeout); DOWN: the app answered
  "DOWN", or with an error status such as `403`.
- ***Notifications fire on a status change found by polling*** — up to ~20 s, or ~30 s if the instance hangs, plus the Eureka refresh delay for a new one.
- ***UI views fetch on demand*** — Metrics, Threads, Logfile (~1 s byte-range polling) etc. are fetched by the browser
  through `/instances/{id}/actuator/**` only while the page is open; otherwise only health/info polling runs.
- ***Consequences*** — services don't depend on SBA (SBA down = no impact on them); SBA must reach every instance at its registered
  address, or it shows OFFLINE; load is one `/health` call per
  instance every 20 s.

<a id="qa-without-eureka"></a>

**Q2. If we don't use Eureka, do we have to list each client in SBA?**

- ***No — only with the static-list option.*** Four ways:

<img src="images/tables/README/no-only-with-the-static-list-option-four-ways.webp" width="700" alt="Table: Four ways to find the instances (SBA client (spring-boot-admin-starter-client), Static list (SimpleDiscoveryClient), Other registry (Kubernetes, Consul, Zookeeper), Manual POST /instances)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Four ways to find the instances -->
| Option                                              | Where configured                                               | List every instance?    | Fits                                                          |
|-----------------------------------------------------|----------------------------------------------------------------|-------------------------|---------------------------------------------------------------|
| **SBA client** (`spring-boot-admin-starter-client`) | each app: `spring.boot.admin.client.url`                       | no — apps self-register | plain VMs, no registry, apps change often                     |
| **Static list** (`SimpleDiscoveryClient`)           | SBA server: `spring.cloud.discovery.client.simple.instances.*` | **yes**, by hand        | 2–3 fixed hosts                                               |
| **Other registry** (Kubernetes, Consul, Zookeeper)  | SBA server: matching Spring Cloud discovery starter            | no                      | Kubernetes (needs RBAC to list services/pods/endpoints)       |
| **Manual** `POST /instances`                        | SBA REST API (script/CI)                                       | per call                | one-off or non-Spring apps with actuator-compatible endpoints |

</details>

The configuration for each option is in
[Ways for Spring Boot Admin to call a service](../docs/spring-boot-admin-connection.md).

- ***SBA client*** — POSTs `/instances` at startup and every 10 s (keep-alive), deregisters on shutdown; if SBA is down
  the app keeps working and only logs a retry warning. SBA's security must accept that POST (here CSRF already ignores
  `/instances`).
- ***Static list*** — no change in the services, but scaling or a port change means editing SBA's config and restarting
  it.

<a id="qa-push-without-eureka"></a>

**Q3. So without Eureka it's a push from the client?**

- ***Only the registration is pushed, and only with the SBA client. Monitoring is still pulled.***

<img src="images/tables/README/q-a.webp" width="700" alt="Table: Q&amp;A (&quot;I exist, here's my URL&quot;, Health / status, Info, metrics, logfile, heap dump, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Q&A -->
| Step                                 | With Eureka (this repo)                     | Without Eureka, SBA client                                  |
|--------------------------------------|---------------------------------------------|-------------------------------------------------------------|
| "I exist, here's my URL"             | SBA **pulls** the list from Eureka          | client **pushes** `POST /instances` at startup + every 10 s |
| Health / status                      | SBA **pulls** `/actuator/health` every 20 s | SBA **pulls** `/actuator/health` every 20 s                 |
| Info, metrics, logfile, heap dump, … | SBA **pulls** `/actuator/*`                 | SBA **pulls** `/actuator/*`                                 |

</details>

```text
client ── POST /instances {name, healthUrl, managementUrl, metadata} ──▶ SBA      (push: registration only)
client ◀── GET /actuator/health, /info, /metrics … ───────────────────── SBA      (pull: everything else)
```

- ***The push carries only name, URLs and metadata*** (e.g. credentials) — no health or metrics data.
- ***SBA must still reach each client's `/actuator`*** — the network/firewall has to allow SBA → app in both setups.
- ***Static list, Kubernetes and Consul involve no push at all.***

<a id="qa-eureka-saves-calls"></a>

**Q4. Does Eureka save SBA from calling every instance, by replacing those calls with one call to Eureka?**

- ***Partly — Eureka replaces only the discovery calls, not health polling.*** SBA still calls every instance itself.

<img src="images/tables/README/traffic-n-instances-sba-client-push-eureka-discove.webp" width="700" alt="Table: Traffic (N instances), SBA client (push), Eureka discovery (this repo) (Discovery / registration, Health polling, Info polling, UI views (metrics, logfile…))">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Traffic (N instances)        | SBA client (push)                         | Eureka discovery (this repo)                                      |
|------------------------------|-------------------------------------------|-------------------------------------------------------------------|
| Discovery / registration     | **N** `POST /instances` to SBA every 10 s | **1** registry fetch from Eureka every 30 s (delta, only changes) |
| Health polling               | **N** `GET /actuator/health` every 20 s   | **N** `GET /actuator/health` every 20 s (same)                    |
| Info polling                 | N every 2 min                             | N every 2 min (same)                                              |
| UI views (metrics, logfile…) | on demand, per instance                   | on demand, per instance (same)                                    |

</details>

- ***Why SBA doesn't just use Eureka's status*** — a Eureka heartbeat only proves the process is alive; SBA's status is
  `/actuator/health`, the aggregate of all health indicators (e.g. order-service's `db` and `ordersCache`), so it shows
  DOWN when Postgres fails while Eureka still says UP.
- ***Eureka gives SBA the URLs, not the data*** — `healthCheckUrl`, management port and metadata tell SBA where to poll;
  metrics, logfile, heap dump etc. exist only on the instance.
- ***`eureka.client.healthcheck.enabled: true` doesn't change this*** — it feeds actuator health into the Eureka UP/DOWN
  status, but SBA still polls for details.
- ***Reducing the load*** — `spring.boot.admin.monitor.status-interval: 60s` (alerts arrive later),
  `info-interval: 5m`. It only matters with hundreds of instances: the default is one light GET per instance every 20 s.
- ***Heartbeats aren't extra cost for SBA*** — services send them anyway so the gateway and order → user calls can find
  each other; SBA just reads the same registry.

<a id="qa-eureka-only"></a>

**Q5. Can we avoid `spring-boot-admin-starter-client` in every service and rely on Eureka alone?**

- ***Yes — this repo already does.*** None of the modules has the SBA client; each needs only Eureka + actuator, and
  admin-server needs only `spring-cloud-starter-netflix-eureka-client` (instances are discovered automatically, no
  per-service SBA config).

What each service needs (already in place):

<img src="images/tables/README/what-each-service-needs-already-in-place.webp" width="700" alt="Table: What each service needs (already in place) (Eureka client, Actuator exposed, Reachable address, Credentials for SBA, Optional: tags)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: What each service needs (already in place) -->
| Need                | Config                                       | Why                                    |
|---------------------|----------------------------------------------|----------------------------------------|
| Eureka client       | `spring-cloud-starter-netflix-eureka-client` | to appear in the registry SBA reads    |
| Actuator exposed    | `management.endpoints.web.exposure.include`  | SBA polls these endpoints              |
| Reachable address   | `eureka.instance.prefer-ip-address: true`    | SBA calls the URL registered in Eureka |
| Credentials for SBA | `metadata-map.user.name` / `user.password`   | actuator is secured                    |
| Optional: tags      | `metadata-map.tags.*`                        | badges in SBA                          |

</details>

If actuator has a port or path of its own, [more metadata keys](../docs/spring-boot-admin-connection.md#where) tell SBA.

SBA client vs Eureka only:

<img src="images/tables/README/sba-client-vs-eureka-only.webp" width="700" alt="Table: SBA client vs Eureka only (Extra dependency in every service, Services need SBA's URL and credentials, New instance appears in SBA, Shutdown removal, Works without a registry, Non-Spring apps)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: SBA client vs Eureka only -->
|                                         | SBA client                                      | Eureka only                                                                      |
|-----------------------------------------|-------------------------------------------------|----------------------------------------------------------------------------------|
| Extra dependency in every service       | yes                                             | **no**                                                                           |
| Services need SBA's URL and credentials | yes                                             | **no**                                                                           |
| New instance appears in SBA             | ≤ 10 s                                          | ≤ ~30–40 s (SBA's registry refresh + Eureka cache)                               |
| Shutdown removal                        | immediate DELETE (if auto-deregistration is on) | immediate on clean shutdown (Eureka cancel), else after lease expiry (~60–90 s here) |
| Works without a registry                | yes                                             | no                                                                               |
| Non-Spring apps                         | possible (`POST /instances`)                    | only if they register with Eureka and expose actuator-style endpoints            |

</details>

- ***Only what's in Eureka shows up*** — a batch job or non-Spring app that doesn't register is invisible to SBA.
- ***Up to ~30 s lag for new instances*** — shorten with `eureka.client.registry-fetch-interval-seconds: 10` on
  admin-server.
- ***The registered address must be reachable from SBA*** — that's where `prefer-ip-address`, Docker networks and NAT
  matter.
- ***Verdict*** — Eureka only is the cleaner choice when Eureka already runs; keep the SBA client for apps outside the
  registry.

<a id="qa-actuator-repositories"></a>

**Q6. What are the `AuditEventRepository` and `HttpExchangeRepository` beans in `ActuatorConfig` for?**

- ***They switch on two actuator endpoints.*** Since Boot 2.2 neither repository is auto-configured; the endpoint exists
  only when a bean of that type is present.

<img src="images/tables/README/bean-endpoint-sba-view-what-is-stored-kept.webp" width="1000" alt="Table: Bean, Endpoint, SBA view, What is stored, Kept (AuditEventRepository (InMemoryAuditEventRepository), HttpExchangeRepository (InMemoryHttpExchangeRepository))">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Bean                                                        | Endpoint                  | SBA view       | What is stored                                                                                  | Kept               |
|-------------------------------------------------------------|---------------------------|----------------|-------------------------------------------------------------------------------------------------|--------------------|
| `AuditEventRepository` (`InMemoryAuditEventRepository`)     | `/actuator/auditevents`   | Audit Log      | `AUTHENTICATION_SUCCESS` / `AUTHENTICATION_FAILURE` for UI and Basic logins ([login audit](#login-audit)) | last 1000 events   |
| `HttpExchangeRepository` (`InMemoryHttpExchangeRepository`) | `/actuator/httpexchanges` | HTTP Exchanges | method, URI, status, time taken, headers, recorded by `HttpExchangesWebFilter` (WebFlux)        | last 100 exchanges |

</details>

- ***Audit events need two parts*** — the repository stores them, but on WebFlux nothing publishes login events until
  `SecurityConfig.auditing(...)` wraps the authentication manager.
- ***In-memory limits*** — lost on restart, one store per instance, fixed size.
- ***Production*** — persist audit events (database, log shipping or SIEM) with your own `AuditEventRepository`; use
  tracing (Zipkin here) and access logs instead of `httpexchanges`, which also records headers that may be sensitive.

<a id="qa-basic-ui-oauth-backend"></a>

**Q7. Can we use Basic auth to log in to the SBA UI but OAuth2 towards the backend services?**

- ***Yes — they are two independent security paths.*** Keep the UI login as it is and swap only the outbound
  credentials from Basic to a bearer token.

<img src="images/tables/README/path-secured-by-today.webp" width="700" alt="Table: Path, Secured by, Today (Browser → SBA UI (:8084), SBA → each service's /actuator/**)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| Path                                 | Secured by                                                       | Today                                                         |
|--------------------------------------|------------------------------------------------------------------|---------------------------------------------------------------|
| Browser → SBA UI (`:8084`)           | admin-server's own `SecurityWebFilterChain` (`SecurityConfig`)   | form/Basic login with `spring.security.user` ([Security](#security)) |
| SBA → each service's `/actuator/**`  | SBA's outbound WebClient (`instance-auth`, `BasicAuthHttpHeaderProvider`) | Basic, from Eureka metadata `user.name` / `user.password`     |

</details>

admin-server side:

1. Add `spring-boot-starter-oauth2-client` and register a `client_credentials` client:

   ```yaml
   spring:
     security:
       oauth2:
         client:
           registration:
             sba:
               provider: idp
               client-id: admin-server
               client-secret: ${SBA_CLIENT_SECRET}
               authorization-grant-type: client_credentials
               scope: actuator
           provider:
             idp:
               token-uri: http://localhost:9000/oauth2/token
   ```

2. Attach the token with a reactive `InstanceExchangeFilterFunction` (SBA 4's server is WebFlux, so not the blocking
   `HttpHeadersProvider`). The manager caches the token and fetches a new one when it expires:

   ```java
   @Bean
   ReactiveOAuth2AuthorizedClientManager authorizedClientManager(ReactiveClientRegistrationRepository registrations,
                                                                 ReactiveOAuth2AuthorizedClientService clients) {
       var manager = new AuthorizedClientServiceReactiveOAuth2AuthorizedClientManager(registrations, clients);
       manager.setAuthorizedClientProvider(
               ReactiveOAuth2AuthorizedClientProviderBuilder.builder().clientCredentials().build());
       return manager;
   }

   @Bean
   InstanceExchangeFilterFunction bearerToken(ReactiveOAuth2AuthorizedClientManager manager) {
       return (instance, request, next) -> manager
               .authorize(OAuth2AuthorizeRequest.withClientRegistrationId("sba").principal("admin-server").build())
               .map(client -> ClientRequest.from(request)
                       .headers(h -> h.setBearerAuth(client.getAccessToken().getTokenValue()))
                       .build())
               .flatMap(next::exchange);
   }
   ```

3. Set `spring.boot.admin.instance-auth.enabled: false` and drop `user.name` / `user.password` from the Eureka
   metadata, otherwise SBA also sends a Basic `Authorization` header that competes with the bearer token.

Each backend service (user, order, product, gateway):

- Add `spring-boot-starter-oauth2-resource-server` with `spring.security.oauth2.resourceserver.jwt.issuer-uri`.
- Require `SCOPE_actuator` on the actuator filter chain.
- To migrate gradually, keep `httpBasic()` next to `oauth2ResourceServer(jwt)` on that chain until every caller has
  switched.

Things to know:

- ***An authorization server is needed*** — this repo has none; add a Spring Authorization Server module (e.g. on
  `:9000`) or run Keycloak via Docker Compose.
- ***Backends see the service, not the person*** — every call, including UI actions SBA proxies (Shutdown, Environment
  update), reaches the backend as the `admin-server` client. To carry the logged-in user's identity, the UI itself must
  use OAuth2 login with token relay, which means giving up Basic for the UI.
- ***Eureka is a third path*** — registration and heartbeats to `:8761` / `:8762` / `:8763` still use Basic via `defaultZone`;
  moving those to OAuth2 is a separate change.

<a id="qa-csrf-exemption-scope"></a>

**Q8. 🔥 `SecurityConfig` exempts `/instances/**` and `/actuator/**` from CSRF. What does a malicious page do with a
logged-in SBA session, and how narrow should the exemption be?**

- ***`/instances/**` is wider than SBA needs, and it covers the proxy.*** Every UI action on a service goes through
  `/instances/{id}/actuator/**` on admin-server ([Q1](#qa-sba-poll-or-push)), so the exemption also drops CSRF
  checks on `POST .../actuator/shutdown`, `.../env`, `.../refresh` and `.../loggers` for ***every*** instance. The only
  session check left on those requests is the session cookie.
- ***Attack*** — an engineer is logged in to `:8084`. A page they open sends
  `POST https://localhost:8084/instances/<id>/actuator/shutdown`. The browser attaches the `SESSION` cookie and SBA
  forwards the call with the Basic credentials from Eureka metadata ([how SBA logs in](#sba-to-services)). `order-service` stops.
- ***What stops it today is SameSite, not CSRF.*** The WebFlux session cookie defaults to `SameSite=Lax`, so a
  ***cross-site*** POST carries no cookie. But SameSite ignores ports: any page on `localhost:*` is ***same-site***
  (the gateway's Swagger UI on `:8080`, a dev server on `:3000`). One XSS on any of them, or a mistake on an internal
  domain shared by many apps, and SameSite does nothing.
- ***`/actuator/**` here is admin-server's own actuator***, so the same trick can call `POST /actuator/shutdown` on
  admin-server, or update its env.
- ***Narrow it to what the SBA reference config shows*** (as of SBA 4.x, 2026):

<img src="images/tables/README/narrow-it-to-what-the-sba-reference-config-shows-a.webp" width="700" alt="Table: Narrow it to what the SBA reference config shows (as of SBA 4.x, 2026) (POST /instances, DELETE /instances/*, /actuator/**)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Narrow it to what the SBA reference config shows (as of SBA 4.x, 2026) -->
| Exempt                       | Why                                               |
|------------------------------|---------------------------------------------------|
| `POST /instances`            | SBA client self-registration (not used here)      |
| `DELETE /instances/*`        | SBA client deregistration (one path segment only) |
| `/actuator/**`               | machine callers of admin-server's own actuator    |

</details>

- ***The UI doesn't need the wider rule.*** The `XSRF-TOKEN` cookie plus the plain (non-XOR) request handler
  ([CSRF](#csrf)) let the SBA app send `X-XSRF-TOKEN` on proxied POSTs. After narrowing, check that changing a
  log level and the Environment form still work. Community posts that tell you to exempt `/instances/**` are usually
  working around a missing token.
- ***Defence in depth*** — add an `Origin`/`Referer` check on unsafe methods, require a separate role for the
  destructive proxied endpoints, and turn `shutdown`/`env` POST off on the services in prod (root
  [FAQ 12.10](../README.md#faq-shared-credentials-blast-radius)).

<a id="qa-heapdump-click-production"></a>

**Q9. 🔥 Someone clicks Heap Dump on a production `order-service` in SBA. What happens to that instance, its callers
and the data?**

- ***The JVM stops while the dump is written.*** `order-service` exposes `heapdump` with `access: unrestricted`.
  Boot's `HeapDumpWebEndpoint` defaults to `live=true`, which runs a ***full GC first***. HotSpot then writes the
  dump at a safepoint, so all application threads are paused for its length. That takes seconds for a small heap
  and can take tens of seconds for a multi-GB one.
- ***Knock-on effects of the pause***:
  - ***Requests*** — Tomcat threads freeze. The gateway and `order-service`'s callers see latency spikes, or timeouts
    if the pause is longer than their read timeout.
  - ***Registry*** — no heartbeats go out (one every 10 s here). If the pause outlasts the lease (30 s configured, ~60 s
    effective), the instance can be evicted and then registers again afterwards (timeline in
    [eureka-server Q2](../eureka-server/README.md#qa-crash-eviction-timeline)).
  - ***SBA itself*** — its own health polls time out, so the instance flips to OFFLINE. Any notifier would page
    someone for an outage SBA caused.
- ***Disk*** — the endpoint writes a temp `.hprof` (about the size of the used heap) to the instance's disk, streams
  it, then deletes it. In a container that can fill ephemeral storage and get the pod evicted. A second request
  during a dump waits for a lock (about 10 s) and then gets `429`.
- ***Data*** — the file holds every live string: the shared `admin` password, the datasource password, sessions,
  cached orders. It travels through admin-server to a browser download folder. That is a data-handling incident,
  not just an ops action.
- ***Production practice***:

<img src="images/tables/README/production-practice.webp" width="700" alt="Table: Production practice (Don't expose heapdump in prod; take dumps with jcmd  GC.heap_dump under a break-glass procedure, Take the instance out of rotation first (Eureka OUT_OF_SERVICE), then dump, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Production practice -->
| Do                                                                          | Instead of                       |
|-----------------------------------------------------------------------------|----------------------------------|
| Don't expose `heapdump` in prod; take dumps with `jcmd <pid> GC.heap_dump` under a break-glass procedure | a button anyone logged in can press |
| Take the instance out of rotation first (Eureka `OUT_OF_SERVICE`), then dump | dumping a node that serves traffic |
| `-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=<encrypted volume>`        | trying to catch an OOM by hand  |
| `?live=false` when you need the garbage too, or want to skip the forced GC   | the default full GC              |
| Class histogram (`jcmd <pid> GC.class_histogram`) for a first look           | a full dump for "what's big?"    |

</details>

<a id="qa-sba-as-alerting"></a>

**Q10. 🔥 Why is SBA a weak primary alerting system, even after you add a notifier?**

- ***It is one observer, polling from one place, holding state in memory.*** Nothing in this module sends alerts
  today: no notifier is configured, so a status change only shows on screen. Adding mail or chat notifiers fixes
  delivery but not these structural problems:
- ***Who watches the watcher*** — if admin-server dies or loses its route to Eureka, every alert stops silently. A
  dead SBA looks exactly like a healthy system.
- ***Wrong vantage point*** — OFFLINE means "SBA couldn't reach it". A partition between SBA and one subnet pages
  you for an outage users don't see ([Q12](#qa-mass-offline-debug)). The reverse case matters more: SBA reaches
  the instance directly, while users going through the gateway get 502s.
- ***Instance granularity, not service health*** — one of three `user-service` instances going DOWN is an alert,
  even though the service is fine. 30 % of requests failing while every `/actuator/health` says UP is no alert at
  all. SBA has no idea of error rate, latency or SLOs.
- ***State resets*** — the event store is in memory. After a restart every instance goes UNKNOWN → UP. Notifiers
  ignore that transition by default (`ignore-changes` defaults include `UNKNOWN:UP`), so a service that is already
  down when SBA starts may never alert.
- ***Detection delay*** — Eureka discovery lag plus up to 20 s until the next check, plus the timeout if the instance hangs
  ([Q1](#qa-sba-poll-or-push)).
- ***Better split***:

<img src="images/tables/README/better-split.webp" width="700" alt="Table: Better split (Paging, Outside-in check, &quot;Is SBA itself alive?&quot;, Drill-down after a page)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Better split -->
| Job                     | Tool                                                                                      |
|-------------------------|-------------------------------------------------------------------------------------------|
| Paging                  | metrics (e.g. a Prometheus registry, not in these poms yet) + alert rules on error rate / latency SLO burn |
| Outside-in check        | a synthetic probe through the gateway, run from outside the cluster                       |
| "Is SBA itself alive?"  | the paging system probes admin-server like any other target                               |
| Drill-down after a page | SBA: env, loggers, threads, Quartz, logfile                                               |

</details>

- ***If SBA does notify*** — wrap the notifier in a reminding notifier for unresolved states and a filtering
  notifier for maintenance windows, and route OFFLINE to a lower severity than DOWN.

<a id="qa-sba-high-availability"></a>

**Q11. 🔥🔥 Run admin-server as two instances behind a load balancer. What breaks with this module's in-memory state,
and is HA worth it at all?**

***Most of the state is per instance, so two copies act as two separate SBAs that share a hostname.*** Fix the
session first, then decide whether you need shared events. Often the honest answer is "one instance, restarted
fast".

- ***What happens to each piece of state***:

<img src="images/tables/README/what-happens-to-each-piece-of-state.webp" width="860" alt="Table: What happens to each piece of state (UI login session, CSRF token, Status history / event store, Notifications, Audit log, HTTP exchanges, Quartz HeartbeatJob)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: What happens to each piece of state -->
| State                         | Where it lives here                                          | With 2 instances behind round-robin                                       | Fix                                                                     |
|-------------------------------|--------------------------------------------------------------|---------------------------------------------------------------------------|-------------------------------------------------------------------------|
| UI login session              | WebFlux in-memory `WebSession`                               | every other request lands on the instance that doesn't know you → back to `/login` | sticky sessions, or Spring Session on Redis (it has a reactive store) |
| CSRF token                    | `XSRF-TOKEN` cookie (`CookieServerCsrfTokenRepository`)      | ***fine***: nothing is stored on the server                               | —                                                                       |
| Status history / event store  | SBA in-memory event store                                    | each instance polls on its own and builds its own timeline; views differ for a few seconds | SBA's Hazelcast support shares the event store across nodes          |
| Notifications                 | none today                                                   | once added, ***each instance sends every alert*** → duplicates            | Hazelcast mode also keeps a "sent notifications" map to de-duplicate (check property names for your SBA version) |
| Audit log, HTTP exchanges     | `InMemory*Repository` ([Q6](#qa-actuator-repositories))      | split across nodes; who logged in where depends on the LB                 | ship audit events to a central store                                     |
| Quartz `HeartbeatJob`         | in-memory job store                                          | runs on both                                                              | harmless here; for real jobs, a clustered JDBC job store                 |

</details>

- ***Load on the services doubles*** — polling isn't split between nodes out of the box, so plan for 2 × N health
  GETs every 20 s. That is negligible at 10 instances. At thousands of instances, raise `status-interval` instead.
- ***Eureka side is fine*** — both register as `ADMIN-SERVER` and both read the same registry.
- ***Is it worth it?*** SBA is ***not in the request path*** ([Overview](#overview)). When it's down, nothing fails for
  users; you lose the console and any SBA alerts.
  - ***Single instance + liveness-based auto-restart*** (Kubernetes restarts it in seconds) + paging from a separate
    system ([Q10](#qa-sba-as-alerting)) covers most teams. A restart costs a re-login and a fresh timeline.
  - ***Cluster with Hazelcast + Spring Session*** only when SBA notifications are a contractual alert path or many
    teams depend on the console. You take on a stateful Hazelcast cluster, its network config and its upgrades.
- ***Monitor*** — whatever pages you must also probe admin-server's own `/actuator/health`. SBA's view of itself
  doesn't count.

<a id="qa-mass-offline-debug"></a>

**Q12. 🔥🔥 SBA suddenly shows `order-service`, `user-service` and `product-service` OFFLINE, while the Eureka dashboard
shows them UP and the gateway serves traffic. Debug it.**

***Different observers disagree, so the cause is on SBA's path or in what SBA measures, not in the services
themselves.*** Eureka UP only proves outbound heartbeats (client → registry). SBA needs the opposite direction plus
a health response inside its timeout.

- ***First clue: which ones?*** The three OFFLINE modules are exactly the ones with Postgres. `gateway-service`,
  `eureka-server` and admin-server itself have no database and stay UP. That points at the ***health endpoint***,
  not the network.
- ***Hypotheses, most likely first***:

<img src="images/tables/README/hypotheses-most-likely-first.webp" width="860" alt="Table: Hypotheses, most likely first (1, 2, 3, 4)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Hypotheses, most likely first -->
| # | Hypothesis | Why it fits | Check |
|---|------------|-------------|-------|
| 1 | `/actuator/health` is slow because the `db` indicator waits on Postgres or on an exhausted Hikari pool | health aggregates `db` (and `show-details: always`). OFFLINE = no answer within SBA's timeout (`spring.boot.admin.monitor.default-timeout`). Cached `GET /api/orders/{id}` keeps working, so the gateway looks fine | `curl -w '%{time_total}' -u admin:admin <instance>/actuator/health` from the admin-server host; Hikari `hikaricp.connections.pending` |
| 2 | Registered address unreachable from SBA | `prefer-ip-address: true` registers an IP. After a Docker network change or VPN reconnect, the IP may still route for the client's own heartbeats but not from SBA | `curl` the exact `healthCheckUrl` from `GET /eureka/apps/ORDER-SERVICE` on the SBA host |
| 3 | admin-server itself is stalled | a long GC pause or a blocked Netty event loop delays every poll | admin-server `jvm.gc.pause`, threaddump: `reactor-http-nio-*` threads in BLOCKED/WAITING |
| 4 | Credentials rotated | ***ruled out for status***: health is public here, so wrong credentials break other views with 401 but don't cause OFFLINE | — |

</details>

- ***Why the gateway doesn't notice #1*** — the gateway checks nothing. It routes on Eureka status, and Eureka
  doesn't use actuator health unless `eureka.client.healthcheck.enabled: true` (not set here). That's why the
  observers disagree.
- ***Fix depends on the cause***:
  - ***Slow DB health*** — bound it: a Hikari `connection-timeout` well below SBA's timeout, so the indicator fails
    fast to DOWN instead of hanging into OFFLINE. Fix the Postgres or pool problem itself. Think about pointing SBA at
    a cheaper group via Eureka metadata `health.path`; the trade-off is that SBA then stops seeing DB trouble.
  - ***Address*** — register a stable, routable address (`eureka.instance.ip-address` / hostname per network) and
    give SBA a network path to the backend subnet.
  - ***SBA stall*** — give it heap, find the blocking call in the threaddump, and don't run anything blocking on
    its event loop.
- ***Prevent the confusion*** — alert on the metric (DB pool wait, health latency), not only on SBA status. Show
  "Eureka UP but SBA OFFLINE" as its own signal: it means "the observer can't see", not "the service is down".
