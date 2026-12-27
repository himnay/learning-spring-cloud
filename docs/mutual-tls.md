# <span style="color:hsl(45,80%,55%)">Mutual TLS between services, step by step</span>

The [root README](../README.md#https) explains what the certificates are for: every service proves which service it is,
and the called service decides whether that one may call it. This page shows how it is built. The same ten steps apply
in another Spring Boot project.

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/mutual-tls/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. 🗺️ [Which client sends which certificate](#callers)
2. 🪜 [From HTTP to mutual TLS in ten steps](#steps)
    - 2.1 [Create a CA and one certificate per service](#step-1)
    - 2.2 [Declare one SSL bundle per service](#step-2)
    - 2.3 [Serve HTTPS and ask for a client certificate](#step-3)
    - 2.4 [Tell the registry that the address is https](#step-4)
    - 2.5 [Call the registry over https](#step-5)
    - 2.6 [Give the Eureka client the bundle](#step-6)
    - 2.7 [Secure the traffic between registry nodes](#step-7)
    - 2.8 [Give every other client the bundle](#step-8)
    - 2.9 [Decide by certificate subject who may call](#step-9)
    - 2.10 [Keep the tests simple](#step-10)
3. ✅ [Check that it works](#verify)
4. ⚠️ [Error messages and surprises](#gotchas)
5. 🧭 [Beyond this demo](#beyond)

<a id="callers"></a>

## <span style="color:hsl(288,80%,58%)">1. 🗺️ <a name="h-01-which-client-sends-which-certificate"><img src="images/icons/heading/mutual-tls/01-which-client-sends-which-certificate.svg" height="36" align="middle" alt="Which client sends which certificate"></a></span>

All key and trust material sits in one Spring Boot **SSL bundle** per service, named `service-identity`. Serving HTTPS
with it is one property. The work is on the calling side, because this stack has five different HTTP clients, and each
one gets the bundle in its own way:

<img src="images/tables/mutual-tls/which-client-sends-which-certificate.webp" width="860" alt="Table: Which client sends which certificate (every service → eureka-server, eureka-server → the other nodes, gateway-service → user, order, product, admin-server → every service, itself included, order-service → …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Which client sends which certificate -->
| Caller → called service                                | Certificate | How the client gets it                                                                                                                                                          |
|--------------------------------------------------------|-------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|
| every service → `eureka-server`                        | yes         | a `RestClientDiscoveryClientOptionalArgs` bean ([`EurekaClientTlsConfig`](../order-service/src/main/java/com/learning/discovery/order/config/EurekaClientTlsConfig.java), one per module), [step 6](#step-6) |
| `eureka-server` → the other nodes                      | yes, required | `Jersey3DiscoveryClientOptionalArgs` and a custom `PeerEurekaNodes` ([`EurekaTlsConfig`](../eureka-server/src/main/java/com/learning/discovery/eureka/config/EurekaTlsConfig.java)), [step 7](#step-7) |
| `gateway-service` → user, order, product               | yes         | the property `spring.cloud.gateway.server.webflux.httpclient.ssl.ssl-bundle`, [step 8](#step-8)                                                                                  |
| `admin-server` → every service, itself included        | yes         | the property `spring.http.clients.ssl.bundle`, [step 8](#step-8)                                                                                                                 |
| `order-service` → `user-service`                       | yes         | an `SSLContext` built from the bundle ([`LoadBalancerConfig`](../order-service/src/main/java/com/learning/discovery/order/config/LoadBalancerConfig.java)), [step 8](#step-8)      |
| `zipkin-server` → `eureka-server`                      | none        | only trusts the CA, through the JVM's trust store ([`DevCaTrust`](../zipkin-server/src/main/java/com/learning/discovery/zipkin/DevCaTrust.java)), [step 8](#step-8)              |
| browser, curl → any service                            | none        | import `certs/out/ca.crt`, or click through the warning                                                                                                                         |
| browser, curl → gateway                                | none        | plain HTTP on port 8080, see [Beyond this demo](#beyond)                                                                                                                        |

</details>

<a id="steps"></a>

## <span style="color:hsl(256,80%,58%)">2. 🪜 <a name="h-02-from-http-to-mutual-tls-in-ten-steps"><img src="images/icons/heading/mutual-tls/02-from-http-to-mutual-tls-in-ten-steps.svg" height="36" align="middle" alt="From HTTP to mutual TLS in ten steps"></a></span>

Steps 1 to 5 set up the server side, 6 to 8 the clients, and 9 the decision who may call.

<a id="step-1"></a>

### Step 1: create a CA and one certificate per service

[`certs/generate-certs.sh`](../certs/generate-certs.sh) does it. Run it once, and again to replace everything:

```bash
./certs/generate-certs.sh          # EXTRA_SAN="DNS:my.host,IP:10.0.0.5" to add names
```

For each of the six services it writes two files into `src/main/resources/tls/`:

- `identity.p12` is the service's own certificate and key, with the subject `CN=<service>,OU=learning-spring-cloud`. It
  is allowed for both directions (`serverAuth` and `clientAuth`).
- `truststore.p12` holds the CA certificate only: whom this service trusts. `zipkin-server` gets just this one.

The CA's key, PEM copies and a `dev-cli` certificate for curl stay in `certs/out/`, which git ignores.

The certificate must list **every host a caller puts in a URL**, in its *subject alternative names* (SAN). Here these
are `localhost`, `127.0.0.1` and `127.0.0.2`: the three registry nodes, and the address that step 4 registers.

<a id="step-2"></a>

### Step 2: declare one SSL bundle per service

A bundle puts a key store and a trust store under a name. This one serves both directions: Tomcat or Netty presents
its certificate as a server, and the HTTP clients present the same one as clients.

```yaml
spring:
  ssl:
    bundle:
      jks:
        service-identity:
          key:
            alias: identity
          keystore:                  # what this service presents
            location: classpath:tls/identity.p12
            password: ${TLS_KEYSTORE_PASSWORD:changeit}
            type: PKCS12
          truststore:                # what this service accepts, from servers and from clients
            location: classpath:tls/truststore.p12
            password: ${TLS_TRUSTSTORE_PASSWORD:changeit}
            type: PKCS12
```

Everything that needs the bundle asks for it by name, so name it after what it is, not after who uses it. The name is
then written in one more place only, and all YAML and Java code refers to that:

```yaml
app:
  tls:
    server-bundle: service-identity   # inbound
    client-bundle: service-identity   # outbound
```

If you later want a public server certificate and an internal client one, that is a change of one line.

<a id="step-3"></a>

### Step 3: serve HTTPS and ask for a client certificate

Every service except the gateway:

```yaml
server:
  ssl:
    bundle: ${app.tls.server-bundle}
    client-auth: want
```

The port stays the same and stops speaking HTTP. Tomcat answers a plain `http://` request with `400 Bad Request`;
Netty, in `admin-server`, just closes the connection.

`want` means: check a certificate if one is sent. The stricter `need` would refuse callers without one, and browsers,
curl and `zipkin-server` have none. It would also refuse them during the handshake, before there is any HTTP, so the
caller gets no response and there is nothing to read in a log. With `want`, the filter of step 9 decides per path and
answers with a readable `403`.

In both modes a certificate from another CA, or an expired one, fails the handshake.

<a id="step-4"></a>

### Step 4: tell the registry that the address is https

Callers never see `server.ssl`. They build the URL from the entry in the registry, so the entry has to say `https`:

```yaml
eureka:
  instance:
    secure-port-enabled: true
    non-secure-port-enabled: false
    ip-address: ${EUREKA_INSTANCE_IP:127.0.0.1}   # a host that is in the certificate
```

- `secure-port-enabled` makes the entry *secure*. The load balancers in the gateway and in `order-service`, and
  Spring Boot Admin, then build `https://` URLs from it.
- `ip-address` replaces the LAN address that `prefer-ip-address: true` would register. That one isn't in the
  certificate, and the host check would fail.

<a id="step-5"></a>

### Step 5: call the registry over https

`defaultZone` becomes `https://user:pass@${eureka.server.instances[n]}/eureka/` in all six modules, and so does
`zipkin.discovery.eureka.service-url` in `zipkin-server`.

<a id="step-6"></a>

### Step 6: give the Eureka client the bundle

The Eureka client doesn't read `spring.ssl.bundle.*`. It only knows its own `eureka.client.tls.*` settings, which point
at files. Setting `spring.http.clients.ssl.bundle` doesn't help either, because the client replaces the request factory
of the `RestClient.Builder` it is given.

It does accept an `SSLContext` on a bean of its own, so each module declares that bean:

```java
@Bean
RestClientDiscoveryClientOptionalArgs restClientDiscoveryClientOptionalArgs(SslBundles sslBundles,
        @Value("${app.tls.client-bundle}") String clientBundle,
        EurekaClientHttpRequestFactorySupplier requestFactorySupplier,
        ObjectProvider<RestClient.Builder> restClientBuilder) {
    var args = new RestClientDiscoveryClientOptionalArgs(requestFactorySupplier,
            () -> restClientBuilder.getIfAvailable(RestClient::builder));
    args.setSSLContext(sslBundles.getBundle(clientBundle).createSslContext());   // trust + own certificate
    return args;                  // the auto-configured one backs off (@ConditionalOnMissingBean)
}
```

`RestClientTransportClientFactories` builds an Apache HttpClient 5 with that context. Since the bundle has a key store,
the client also answers when the registry asks for its certificate.

<a id="step-7"></a>

### Step 7: secure the traffic between registry nodes

A registry node calls other nodes in two ways, and they need separate treatment:

- **Its own Eureka client** uses Jersey on the server's classpath. `EurekaTlsConfig` sets the `SSLContext` on
  `Jersey3DiscoveryClientOptionalArgs`.
- **Replication** has its own Jersey clients, which Spring Cloud builds with the JVM's default trust store and without
  a certificate. `EurekaTlsConfig` therefore replaces the `PeerEurekaNodes` bean with one that builds the same client
  on the bundle's `SSLContext`.

One thing is lost: the peer URLs are no longer re-read on `/actuator/refresh`. The regular update of the peer list,
every 10 minutes, still runs. The [eureka-server README](../eureka-server/README.md#https) has the details.

<a id="step-8"></a>

### Step 8: give every other client the bundle

- **Gateway:** `spring.cloud.gateway.server.webflux.httpclient.ssl.ssl-bundle: ${app.tls.client-bundle}`. The routes
  stay `lb://ORDER-SERVICE`, because the load balancer sees that the entry is secure and picks `https` itself.
- **Spring Boot Admin:** `spring.http.clients.ssl.bundle: ${app.tls.client-bundle}`. SBA builds its client from Boot's
  `WebClient.Builder`, so this covers health polling and every page. Details are in the
  [admin-server README](../admin-server/README.md#https).
- **order-service → user-service:** `LoadBalancerConfig` builds a JDK `HttpClient` with
  `.sslContext(bundle.createSslContext())` for the `@LoadBalanced` builder.
- **zipkin-server:** Zipkin switches off Boot's auto-configuration, and its Eureka code has no TLS setting. `DevCaTrust`
  copies `tls/truststore.p12` to a temporary file and sets `javax.net.ssl.trustStore` before Zipkin starts. That gives
  it trust but no certificate of its own, which is why the registry doesn't insist on one for `/eureka/apps`.

<a id="step-9"></a>

### Step 9: decide by certificate subject who may call

The handshake proves only that our CA issued the certificate, and it issued one to every service. Which of them may
call **this** service is a separate question. `ClientCertificateSubjectFilter` answers it, in a
[servlet version](../order-service/src/main/java/com/learning/discovery/order/config/ClientCertificateSubjectFilter.java)
for eureka, user, order and product, and a
[WebFlux version](../admin-server/src/main/java/com/learning/discovery/admin/config/ClientCertificateSubjectFilter.java)
for `admin-server`:

```yaml
app:
  tls:
    client-cert:
      allowed-subjects:                          # order-service: only these callers
        - "CN=gateway-service,OU=learning-spring-cloud"
        - "CN=admin-server,OU=learning-spring-cloud"
      required-paths: []                         # eureka-server: ["/eureka/peerreplication/**"]
```

<img src="images/tables/mutual-tls/step-9-decide-by-certificate-subject-who-may-call.webp" width="700" alt="Table: Step 9: decide by certificate subject who may call (a certificate whose subject is listed, a certificate with any other subject, none, on a path in required-paths, none, on any other path)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Step 9: decide by certificate subject who may call -->
| The request arrives with                | Result                                                                            |
|-----------------------------------------|-----------------------------------------------------------------------------------|
| a certificate whose subject is listed   | goes on to Spring Security, where the login is still checked                      |
| a certificate with any other subject    | `403 client certificate subject not allowed: CN=…`, and a warning in the log      |
| none, on a path in `required-paths`     | `403 client certificate required`                                                 |
| none, on any other path                 | goes on to Spring Security                                                        |

</details>

Some details worth knowing when you explain or copy the filter:

- **It doesn't check the certificate itself.** The TLS layer has already done that and passes the certificate along: as
  the request attribute `jakarta.servlet.request.X509Certificate` in Tomcat, and through `getSslInfo()` in WebFlux.
- **It compares the whole subject**, as `X500Principal`. Upper and lower case don't matter, but the order of the parts
  does. Don't compare strings or match only the CN with a regular expression: that is how a certificate for
  `CN=gateway-service-evil` slips through.
- **It runs before Spring Security** (order `-110` against `-100`), so a service that isn't allowed is refused before
  its password is looked at. Both must pass.
- **It is off when TLS is off**, through `@ConditionalOnBooleanProperty("server.ssl.enabled", matchIfMissing = true)`.
  The tests use that.
- **It can be strict.** `required-paths: ["/**"]` demands a certificate from everyone, browsers and curl included. The
  services keep working among themselves, because each of them really does send its certificate.

<a id="step-10"></a>

### Step 10: keep the tests simple

The integration tests call the embedded server over plain HTTP, with `server.ssl.enabled: false`. TLS has tests of its
own:

- `ClientCertificateSubjectFilterTests` in each service cover the four rows of the table above, and a certificate with
  the right CN but another OU.
- [`EurekaTlsTests`](../eureka-server/src/test/java/com/learning/discovery/eureka/EurekaTlsTests.java) keeps TLS on and
  does real handshakes: with the node's certificate, without one, and with a client that doesn't trust the CA.

<a id="verify"></a>

## <span style="color:hsl(33,80%,58%)">3. ✅ <a name="h-03-check-that-it-works"><img src="images/icons/heading/mutual-tls/03-check-that-it-works.svg" height="36" align="middle" alt="Check that it works"></a></span>

```bash
export CURL_CA_BUNDLE=certs/out/ca.crt; C=certs/out

# no certificate: allowed, the password decides → 200
curl -u admin:admin -H 'Accept: application/json' https://localhost:8761/eureka/apps

# a certificate from our CA that is on nobody's list → 403 client certificate subject not allowed: CN=dev-cli,…
curl -u admin:admin --cert $C/dev-cli.crt --key $C/dev-cli.key https://localhost:8761/eureka/apps

# the gateway may call order-service → 200; order-service may not call product-service → 403
curl -u admin:admin --cert $C/gateway-service.crt --key $C/gateway-service.key https://127.0.0.1:8082/api/orders
curl -u admin:admin --cert $C/order-service.crt --key $C/order-service.key https://127.0.0.1:8083/api/products

# replication insists on a certificate → 403 client certificate required
curl -u admin:admin -H 'Content-Type: application/json' -d '{"replicationList":[]}' \
     https://localhost:8761/eureka/peerreplication/batch/

# gateway → order-service → user-service, every hop with certificates → 200
curl -u admin:admin http://localhost:8080/api/orders/101/with-user

# the server really asks for a client certificate
openssl s_client -connect localhost:8761 -CAfile $C/ca.crt </dev/null | grep -A1 'Acceptable client certificate CA names'
```

In the registry, every service except the gateway shows `securePort … enabled=true`. On each Eureka dashboard, *DS
Replicas* lists the other nodes. In Spring Boot Admin every instance is `UP`, with an `https://` health URL for all but
the gateway.

<a id="gotchas"></a>

## <span style="color:hsl(0,80%,58%)">4. ⚠️ <a name="h-04-error-messages-and-surprises"><img src="images/icons/heading/mutual-tls/04-error-messages-and-surprises.svg" height="36" align="middle" alt="Error messages and surprises"></a></span>

<img src="images/tables/mutual-tls/error-messages-and-surprises.webp" width="860" alt="Table: Error messages and surprises (PKIX path building failed, unable to find valid certification path, No subject alternative names matching …, 403 client certificate subject not allowed, handshake alert …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Error messages and surprises -->
| You see                                                                | Why                                                                                                          | What to do                                                                                                          |
|------------------------------------------------------------------------|--------------------------------------------------------------------------------------------------------------|---------------------------------------------------------------------------------------------------------------------|
| `PKIX path building failed`, `unable to find valid certification path` | the caller doesn't trust the CA                                                                              | check that this client uses the bundle (steps 6 to 8); after running the script again, rebuild and restart everything, because it creates a new CA |
| `No subject alternative names matching …`                              | the host in the URL isn't in the certificate, usually because an instance registered its LAN address         | set `eureka.instance.ip-address`, or run the script with `EXTRA_SAN`                                                |
| `403 client certificate subject not allowed`                           | the subject isn't in the called service's list, or its parts are in another order                            | copy the exact subject from the warning in the called service's log                                                 |
| handshake alert `bad_certificate` or `certificate_unknown`             | the caller sent a certificate from another CA, or an expired one                                             | send the right one or none; a bad certificate isn't treated as no certificate                                       |
| `400` from a URL that used to work                                     | it still says `http://`                                                                                      | change bookmarks, Postman and scripts to `https://`                                                                 |
| the browser warns about the dashboards or Swagger UI                   | it doesn't know the private CA                                                                               | import `certs/out/ca.crt`, or click through; if it offers to pick a certificate, cancel                             |
| `Cannot clean connections … Client instance has been closed`           | a race in Eureka's own `EurekaJersey3ClientImpl` when a node shuts down                                      | nothing, it is harmless                                                                                             |

</details>

Two things fail **silently**:

- **A caller that sends no certificate.** With `want`, it is simply let through, so you won't notice that a client was
  built without the key store. Set `required-paths: ["/**"]` for a while to find it.
- **The status links on the Eureka dashboard point at `http://`.** Spring Cloud always builds them that way, and only
  the health-check URL has an `https` version. No request is routed through them.

**Replacing certificates.** Tomcat can load a renewed key store without a restart (`reload-on-update: true` on the
bundle), but only from a `file:` location, and here the stores are inside the jar. The clients read theirs once, at
startup. So a new CA means restarting everything; new service certificates from the same CA need only their own
service restarted.

<a id="beyond"></a>

## <span style="color:hsl(170,80%,58%)">5. 🧭 <a name="h-05-beyond-this-demo"><img src="images/icons/heading/mutual-tls/05-beyond-this-demo.svg" height="36" align="middle" alt="Beyond this demo"></a></span>

- **TLS at the gateway.** Give it `server.ssl.bundle` and a secure registration in the same way. Leave `client-auth`
  off, since public clients have no certificate, and use a certificate from a public CA in a second bundle.
- **No shared password.** Once a certificate identifies every caller, the `admin` login between services can go: set
  `required-paths: ["/**"]` and authorise by subject.
- **A stronger identity than the subject.** Production setups often put a SPIFFE ID
  (`spiffe://org/ns/orders/sa/order-service`) in the certificate's SAN and authorise on that. If roles should come from
  the certificate, Spring Security's `http.x509()` maps the subject to a user.
- **Real certificates.** On Kubernetes, cert-manager or a service mesh replaces the script. On VMs, use an internal CA
  such as Vault PKI, with short-lived certificates and `reload-on-update`.
