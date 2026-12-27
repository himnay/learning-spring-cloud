# <span style="color:hsl(201,80%,58%)">Eureka internals</span>

Inside, a Eureka registry is a map in memory and a timer. Services put themselves on the map and keep reporting. The
timer removes those that have gone silent. Everything else on this page answers one of two questions: how do the nodes
share the map, and how do the callers read it?

You don't need this page to use the registry; the [eureka-server README](../README.md) is enough for that. It helps when
you want to know why a change takes so long to arrive, or how such a system is built.

Eureka is a library by Netflix and knows nothing about Spring. Spring Cloud Netflix starts it inside a Spring Boot
application and replaces a few parts. This page was checked against the sources of Eureka 2.0.6 and Spring Cloud Netflix
5.0.3 (as of 2026).

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/eureka-internals/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. [The registry in one picture](#eureka-core-internals)
2. [A lease: how long an entry lives](#core-3)
3. [Writing: a service registers](#core-4)
4. [Copying the change to the other nodes](#core-9)
5. [When two nodes disagree](#core-5)
6. [Reading: why news arrives late](#core-8)
7. [When many go silent at once](#core-7)
8. [How a node starts](#core-6)
9. [The client: a copy of the list in every service](#eureka-client-internals)
10. [Which node a client talks to](#client-transport)
11. [Ideas to take with you](#core-11)
12. [Reference](#reference)
    - 12.1 [Which class does what](#core-1)
    - 12.2 [Settings](#core-10)
    - 12.3 [What it is built with](#core-12)

<a id="eureka-core-internals"></a>

<a id="1-the-registry-in-one-picture"></a>
## <span style="color:hsl(20,80%,58%)">1. <a name="h-01-the-registry-in-one-picture"><img src="images/icons/heading/eureka-internals/01-the-registry-in-one-picture.svg" height="36" align="middle" alt="The registry in one picture"></a></span>

<img src="images/diagrams/eureka-internals-01-the-registry-in-one-picture.jpg" width="1000" alt="The registry in one picture">

The map has two levels: first the service name, then the instance. `ORDER-SERVICE` leads to one entry per running
`order-service`. Nothing is written to disk. A node that restarts gets its map back from another node, or from the
services themselves, because each of them keeps reporting.

The next sections follow the arrows, from left to right.

<a id="core-3"></a>

<a id="2-a-lease-how-long-an-entry-lives"></a>
## <span style="color:hsl(80,80%,50%)">2. <a name="h-02-a-lease-how-long-an-entry-lives"><img src="images/icons/heading/eureka-internals/02-a-lease-how-long-an-entry-lives.svg" height="36" align="middle" alt="A lease: how long an entry lives"></a></span>

An entry isn't owned forever. It comes with a **lease**, which says how long it stays valid without news from its owner.
Each heartbeat starts the time again. No heartbeat, no lease, no entry.

A service that shuts down normally cancels its lease, and the entry is gone at once. After a crash, the lease has to run
out. Every 30 seconds the timer goes through the map and removes the entries whose lease is over.

You would expect that to happen 30 seconds after the last heartbeat, since that is the lease time we configured. It
takes twice as long. A heartbeat stores "now **plus** 30 seconds", and the check adds the 30 seconds again:

```java
void renew()        { lastUpdateTimestamp = now + duration; }                 // too much by one duration
boolean isExpired() { return now > lastUpdateTimestamp + duration + extra; }
```

The authors know about it and leave it, because too many systems rely on the timing. Add the wait for the next timer run,
and a crashed instance disappears after 60 to 90 seconds.

The `extra` protects against a pause of the registry itself. If a long garbage collection makes the timer run 20 seconds
late, no heartbeat could come in during that time either. So every lease gets those 20 seconds on top.

<a id="core-4"></a>

<a id="3-writing-a-service-registers"></a>
## <span style="color:hsl(300,70%,60%)">3. <a name="h-03-writing-a-service-registers"><img src="images/icons/heading/eureka-internals/03-writing-a-service-registers.svg" height="36" align="middle" alt="Writing: a service registers"></a></span>

The node changes its map, answers, and only then tells the other nodes:

<img src="images/diagrams/eureka-internals-02-writing-a-service-registers.jpg" width="1000" alt="Writing: a service registers">

*Note the change, clear the prepared answers* is for the callers that read later. The **note of the change** lets callers ask "what is new?" instead
of loading the whole list; it is kept for 3 minutes. The **prepared answers** are explained in
[section 6](#core-8).

A replicated change carries the header `x-netflix-discovery-replication: true`. That's how `peer2` knows that it must not
send it on, and why a change doesn't travel in circles.

<a id="core-9"></a>

<a id="4-copying-the-change-to-the-other-nodes"></a>
## <span style="color:hsl(165,80%,45%)">4. <a name="h-04-copying-the-change-to-the-other-nodes"><img src="images/icons/heading/eureka-internals/04-copying-the-change-to-the-other-nodes.svg" height="36" align="middle" alt="Copying the change to the other nodes"></a></span>

`order-service` never waits for `peer2`. If it did, one slow node would slow down every service. So each node keeps **a
separate queue for every other node**, and worker threads empty it.

Heartbeats make up nearly all of the traffic, and most of the design is about sending fewer requests:

- **Batches.** The queue collects for up to half a second, or 250 changes, and sends them as one request.
- **The newest wins.** If a heartbeat of the same instance is still waiting in the queue, the new one replaces it.

**When the other node doesn't answer,** the batch is tried again: after 100 ms if there is no connection, and after a
second if the node is too slow or answers `503`. Any other error is final, and the batch is thrown away.

**A change can get lost.** The queue holds 10,000 changes and then drops the oldest. A heartbeat that is still waiting
when the next one is due is dropped, too. That sounds careless, but it is safe, because the next heartbeat repairs the
damage, as the next section shows.

<a id="core-5"></a>

<a id="5-when-two-nodes-disagree"></a>
## <span style="color:hsl(45,80%,50%)">5. <a name="h-05-when-two-nodes-disagree"><img src="images/icons/heading/eureka-internals/05-when-two-nodes-disagree.svg" height="36" align="middle" alt="When two nodes disagree"></a></span>

There is no leader and no vote. Instead, every instance carries the time at which its own data last changed, the
`lastDirtyTimestamp`, and **the newer data wins**.

That time is part of each heartbeat, so the node can compare it with what is on its map:

<img src="images/tables/eureka-internals/when-two-nodes-disagree.webp" width="700" alt="Table: When two nodes disagree (has the same data, doesn't know the instance, has older data, has newer data)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: When two nodes disagree -->
| The node …                       | It answers                            | Then the sender …                                       |
|----------------------------------|---------------------------------------|---------------------------------------------------------|
| has the same data                | `200`                                 | does nothing                                            |
| doesn't know the instance        | `404`                                 | registers the instance, with all its data               |
| has **older** data               | `404`                                 | the same                                                |
| has **newer** data               | to a service: `200`<br/>to another node: `409` with the newer data | nothing<br/>takes over the newer data |

</details>

This works for services and for nodes that pass a heartbeat on. Whatever went wrong before, a lost message, a restarted
node, or an entry removed by mistake, is put right within one heartbeat, here 10 seconds. No other repair mechanism is
needed. [Q4](../README.md#qa-lost-replication) plays through an example.

The price is that the nodes may differ for a moment. Eureka accepts that, because an old list is more useful than no
list (the root README's [FAQ](../../README.md#faq-eureka-ap) compares it with other registries).

<a id="core-8"></a>

<a id="6-reading-why-news-arrives-late"></a>
## <span style="color:hsl(260,60%,65%)">6. <a name="h-06-reading-why-news-arrives-late"><img src="images/icons/heading/eureka-internals/06-reading-why-news-arrives-late.svg" height="36" align="middle" alt="Reading: why news arrives late"></a></span>

Every service asks for the list every 30 seconds. Turning the map into JSON each time would be a waste, since the answer
is nearly always the same. So a node keeps prepared answers, in **two caches**, one behind the other:

<img src="images/diagrams/eureka-internals-03-reading-why-news-arrives-late.jpg" width="1000" alt="Reading: why news arrives late">

- The **read-write cache** is always right: each change to the map clears the answers it affects.
- The **read-only cache** is what callers normally get. It is refreshed every 30 seconds and doesn't notice changes in
  between. That is the first reason why a new instance takes a while to be used. The caller's own copy and its load
  balancer add more; [Q2](../README.md#qa-crash-eviction-timeline) adds everything up.

`eureka.server.use-read-only-response-cache: false` skips the read-only cache. The answers are then always fresh, and
have to be built more often.

The dashboard reads the map directly. That's why it can already show an instance that the gateway doesn't know yet.

<a id="core-7"></a>

<a id="7-when-many-go-silent-at-once"></a>
## <span style="color:hsl(120,60%,45%)">7. <a name="h-07-when-many-go-silent-at-once"><img src="images/icons/heading/eureka-internals/07-when-many-go-silent-at-once.svg" height="36" align="middle" alt="When many go silent at once"></a></span>

If one instance goes silent, it has probably crashed. If half of them do, the network is the more likely cause, and
removing them all would make things worse. Eureka has two brakes for that case.

**Self-preservation stops the timer from removing anything.** The node counts the heartbeats of the last minute and
compares them with a threshold. This repo has 8 instances with 6 heartbeats a minute each, so 48 are expected. The
threshold is half of that:

<img src="images/tables/eureka-internals/when-many-go-silent-at-once.webp" width="700" alt="Table: When many go silent at once (none, 3, 4)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: When many go silent at once -->
| Instances that go silent | Heartbeats per minute | More than 24? | Silent instances are … |
|--------------------------|-----------------------|---------------|------------------------|
| none                     | 48                    | yes           | –                      |
| 3                        | 30                    | yes           | removed                |
| 4                        | 24                    | no            | kept                   |

</details>

The threshold grows with every new instance and shrinks with every one that is removed. The node also counts again every
15 minutes. It ignores the new number if it is suspiciously low; otherwise a big failure would lower the threshold and
switch off the protection.

**The second brake limits each run.** Even when self-preservation is off, one run removes only a share of the list, and
picks the instances at random, so that no service loses all of its instances first.

[Q1](../README.md#qa-self-preservation) and [Q3](../README.md#qa-eviction-cap) have the formulas and more examples.

> **A setting that is easy to forget:** the server doesn't measure how often clients send heartbeats, you have to tell
> it. `expected-client-renewal-interval-seconds` must be the same as the clients' `lease-renewal-interval-in-seconds`,
> here 10. With the default of 30 the server would expect only a third of the heartbeats, and self-preservation would
> start far too late.

<a id="core-6"></a>

<a id="8-how-a-node-starts"></a>
## <span style="color:hsl(30,80%,55%)">8. <a name="h-08-how-a-node-starts"><img src="images/icons/heading/eureka-internals/08-how-a-node-starts.svg" height="36" align="middle" alt="How a node starts"></a></span>

A node is also a client of the other nodes, and that's how it gets its first list:

<img src="images/diagrams/eureka-internals-04-how-a-node-starts.jpg" width="851" alt="How a node starts">

What if there is nobody to copy from? Netflix's answer is careful: refuse to give out the list for 5 minutes (`403`), so
that no caller replaces a good copy with an empty one. A single node would then be useless for its first 5 minutes.
Spring Cloud therefore pretends that at least one instance was found
(`eureka.instance.registry.default-open-for-traffic-count: 1`), and the node answers at once.
[Q5](../README.md#qa-full-outage-cold-restart) shows when that is a problem.

<a id="eureka-client-internals"></a>
<a id="client-3"></a>

<a id="9-the-client-a-copy-of-the-list-in-every-service"></a>
## <span style="color:hsl(190,70%,50%)">9. <a name="h-09-the-client-a-copy-of-the-list-in-every-service"><img src="images/icons/heading/eureka-internals/09-the-client-a-copy-of-the-list-in-every-service.svg" height="36" align="middle" alt="The client: a copy of the list in every service"></a></span>

Each service has its own copy of the whole list in memory. When the gateway looks up `ORDER-SERVICE`, it reads that copy
and calls nobody. This is why lookups cost nothing, and why the services still find each other when the registry is
down.

The rest of the client's work is to keep the copy and its own entry up to date.

**Starting.** The client loads the whole list first, and registers only when the application can take requests:

<img src="images/diagrams/eureka-internals-05-the-client-a-copy-of-the-list-in-every-service.jpg" width="1000" alt="The client: a copy of the list in every service">

**The heartbeat, every 10 seconds.** A `404` means "I don't know you", and the client registers again:

<img src="images/diagrams/eureka-internals-06-the-client-a-copy-of-the-list-in-every-service.jpg" width="674" alt="The client: a copy of the list in every service">

**The update, every 30 seconds.** Only the changes are sent, together with a hash of the whole list. The client applies
the changes, computes the hash of its own copy, and compares. If they differ, it has missed something and loads
everything again:

<img src="images/diagrams/eureka-internals-07-the-client-a-copy-of-the-list-in-every-service.jpg" width="1000" alt="The client: a copy of the list in every service">

The hash is simply the number of instances per status, such as `UP_8_`. The event at the end is for others in the same
application. Spring Boot Admin uses it to look for new instances.

**When its own data changes,** for example the status, the client sends it again right away. A limit of about four times
a minute keeps a service whose status flips back and forth from flooding the registry.

<a id="client-2"></a>

**When the registry is slow,** the client asks less often. If a heartbeat or an update takes longer than its interval, the
client doubles the interval, up to ten times the normal value. After the next success it is back to normal.

**When the service shuts down,** it sends `DELETE /eureka/apps/ORDER-SERVICE/{id}`.

<a id="client-transport"></a>

<a id="10-which-node-a-client-talks-to"></a>
## <span style="color:hsl(340,70%,60%)">10. <a name="h-10-which-node-a-client-talks-to"><img src="images/icons/heading/eureka-internals/10-which-node-a-client-talks-to.svg" height="36" align="middle" alt="Which node a client talks to"></a></span>

Every client has the list of nodes from `defaultZone`, in random order. It takes the first that answers and stays with it.
If a call fails, it tries the next node, at most three in one go.

About every 20 minutes it drops the connection and chooses again. Without that, all clients would stay on the nodes that
happened to run first, and a restarted node would have nothing to do. The time varies at random between 10 and 30
minutes, so that not all of them move at the same moment.

Reading and writing use separate connections, so a service can register with one node and read from another.

<a id="client-4"></a>

**HTTPS.** The client doesn't use Spring Boot's SSL bundle by itself, but it accepts an `SSLContext` on a bean, and every
connection to the registry then uses it. The connections between the nodes need one of their own.
[Step 6](../../docs/mutual-tls.md#step-6) and [step 7](../../docs/mutual-tls.md#step-7) of the TLS page show both beans.

<a id="core-11"></a>
<a id="client-5"></a>

<a id="11-ideas-to-take-with-you"></a>
## <span style="color:hsl(20,80%,58%)">11. <a name="h-11-ideas-to-take-with-you"><img src="images/icons/heading/eureka-internals/11-ideas-to-take-with-you.svg" height="36" align="middle" alt="Ideas to take with you"></a></span>

These are worth knowing beyond Eureka. In an interview, each is a good answer to "how would you build a …?".

<img src="images/tables/eureka-internals/ideas-to-take-with-you.webp" width="860" alt="Table: Ideas to take with you (Lease, Repair by repetition, Last writer wins, Batching and coalescing, Bulkhead, Delta plus checksum, Fail open, Smart client, simple server, Back-off and random timing)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Ideas to take with you -->
| Idea                         | In Eureka                                                          | What it is good for                                         |
|------------------------------|--------------------------------------------------------------------|-------------------------------------------------------------|
| Lease                        | an entry lives only as long as heartbeats come ([2](#core-3))       | nobody has to detect a crash                                |
| Repair by repetition         | the next heartbeat fixes any lost message ([5](#core-5))            | no special recovery code                                    |
| Last writer wins             | the newer `lastDirtyTimestamp` counts ([5](#core-5))                | no leader, no locks between nodes                           |
| Batching and coalescing      | one request for up to 250 changes ([4](#core-9))                    | cheap replication                                           |
| Bulkhead                     | a queue of its own for each node ([4](#core-9))                     | one slow node doesn't hold up the others                    |
| Delta plus checksum          | send the changes and a hash ([9](#client-3))                        | small updates, and mistakes are noticed                     |
| Fail open                    | rather an old list than none ([7](#core-7))                         | a broken network doesn't stop everything                    |
| Smart client, simple server  | copy, failover and load balancing are in the client ([9](#client-3)) | the registry isn't needed for each call                    |
| Back-off and random timing   | slower after a timeout, reconnects spread out ([9](#client-2), [10](#client-transport)) | no wave of requests when the registry recovers |

</details>

The classic design patterns are there too:

- **Decorator:** the client's HTTP layers. One layer renews the connection, one tries the next node, one follows
  redirects, and each wraps the next behind the same interface, `EurekaHttpClient`.
- **Template method:** `PeerEurekaNodes` manages the list of nodes and leaves one step open, `createPeerEurekaNode(url)`.
  Our [`EurekaTlsConfig`](../src/main/java/com/learning/discovery/eureka/config/EurekaTlsConfig.java) fills it in with a
  client that uses our certificates.
- **Chain of responsibility:** a list of small rules decides which status an instance really has when someone has set it
  by hand. The first rule that fits decides.
- **Observer:** a changed status triggers a new registration, and a refreshed list becomes a Spring event.
- **Adapter:** `EurekaDiscoveryClient` makes Eureka look like Spring's general `DiscoveryClient`. The gateway doesn't know
  which registry it uses.

<a id="reference"></a>

<a id="12-reference"></a>
## <span style="color:hsl(80,80%,50%)">12. <a name="h-12-reference"><img src="images/icons/heading/eureka-internals/12-reference.svg" height="36" align="middle" alt="Reference"></a></span>

<a id="core-1"></a>
<a id="core-2"></a>
<a id="client-1"></a>

### <span style="color:hsl(300,70%,60%)">12.1 Which class does what</span>

Start here when you want to read the code or set a breakpoint.

<img src="images/tables/eureka-internals/which-class-does-what.webp" width="700" alt="Table: Which class does what (AbstractInstanceRegistry, PeerAwareInstanceRegistryImpl, InstanceRegistry (Spring Cloud), Lease, EvictionTask, ResponseCacheImpl, PeerEurekaNodes, PeerEurekaNode, AcceptorExecutor, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Which class does what -->
| In the server                                      | Job                                                                             |
|----------------------------------------------------|---------------------------------------------------------------------------------|
| `AbstractInstanceRegistry`                         | the map: register, renew, cancel, remove; also the list of recent changes       |
| `PeerAwareInstanceRegistryImpl`                    | extends it with replication, self-preservation and the copy at startup          |
| `InstanceRegistry` (Spring Cloud)                  | extends that again; publishes Spring events such as `EurekaInstanceRegisteredEvent` |
| `Lease`, `EvictionTask`                            | the lease, and the timer that removes expired ones                              |
| `ResponseCacheImpl`                                | the two caches                                                                  |
| `PeerEurekaNodes`, `PeerEurekaNode`                | the other nodes; one object with a queue for each                               |
| `AcceptorExecutor`, `ReplicationTaskProcessor`     | build the batches; send them and decide about a retry                           |
| `InstanceResource`, `ApplicationsResource`         | the REST API: heartbeats and goodbyes; the list and its changes                 |

</details>

<img src="images/tables/eureka-internals/in-the-client-job.webp" width="700" alt="Table: In the client, Job (DiscoveryClient, CloudEurekaClient (Spring Cloud), ApplicationInfoManager, InstanceInfoReplicator, TimedSupervisorTask, SessionedEurekaHttpClient, RetryableEurekaHttpClient)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| In the client                                      | Job                                                                             |
|----------------------------------------------------|---------------------------------------------------------------------------------|
| `DiscoveryClient`                                  | the copy of the list, and the timers                                            |
| `CloudEurekaClient` (Spring Cloud)                 | extends it; publishes the `HeartbeatEvent`                                      |
| `ApplicationInfoManager`, `InstanceInfoReplicator` | the service's own data; send it again when it changes                           |
| `TimedSupervisorTask`                              | runs heartbeat and update, and slows down after a timeout                       |
| `SessionedEurekaHttpClient`, `RetryableEurekaHttpClient` | renews the connection; tries the next node                                |

</details>

<a id="core-10"></a>

### <span style="color:hsl(165,80%,45%)">12.2 Settings</span>

The ones you are most likely to need. `EurekaServerConfigBean` and `EurekaClientConfigBean` contain all of them.

<img src="images/tables/eureka-internals/settings.webp" width="860" alt="Table: Settings (eviction-interval-timer-in-ms, retention-time-in-m-s-in-delta-queue, peer-node-connect-timeout-ms, peer-node-read-timeout-ms, max-elements-in-peer-replication-pool, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Settings -->
| `eureka.server.…`                                 | Default            | Here              | Section        |
|---------------------------------------------------|--------------------|-------------------|----------------|
| `eviction-interval-timer-in-ms`                   | 60 s               | 30 s              | [2](#core-3)   |
| `retention-time-in-m-s-in-delta-queue`            | 3 min              | default           | [3](#core-4)   |
| `peer-node-connect-timeout-ms`, `peer-node-read-timeout-ms` | 200 ms   | default           | [4](#core-9)   |
| `max-elements-in-peer-replication-pool`           | 10,000             | default           | [4](#core-9)   |
| `peer-eureka-nodes-update-interval-ms`            | 10 min             | default           | how often `defaultZone` is read again |
| `response-cache-update-interval-ms`               | 30 s               | default           | [6](#core-8)   |
| `use-read-only-response-cache`                    | `true`             | default           | [6](#core-8)   |
| `enable-self-preservation`                        | `true`             | `true`            | [7](#core-7)   |
| `renewal-percent-threshold`                       | 0.85               | 0.5; `prod`: 0.85 | [7](#core-7)   |
| `expected-client-renewal-interval-seconds`        | 30                 | 10                | [7](#core-7)   |
| `renewal-threshold-update-interval-ms`            | 15 min             | default           | [7](#core-7)   |
| `wait-time-in-ms-when-sync-empty`                 | 5 min              | default           | [8](#core-6)   |

</details>

<img src="images/tables/eureka-internals/in-every-client-default-here-section.webp" width="700" alt="Table: In every client, Default, Here, Section (eureka.instance.lease-renewal-interval-in-seconds, eureka.instance.lease-expiration-duration-in-seconds, eureka.client.registry-fetch-interval-seconds, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

| In every client                                                       | Default | Here    | Section                   |
|-----------------------------------------------------------------------|---------|---------|---------------------------|
| `eureka.instance.lease-renewal-interval-in-seconds`                   | 30      | 10      | [2](#core-3)              |
| `eureka.instance.lease-expiration-duration-in-seconds`                | 90      | 30      | [2](#core-3)              |
| `eureka.client.registry-fetch-interval-seconds`                       | 30      | default | [9](#client-3)            |
| `eureka.client.transport.sessioned-client-reconnect-interval-seconds` | 20 min  | default | [10](#client-transport)   |

</details>

<a id="core-12"></a>

### <span style="color:hsl(45,80%,50%)">12.3 What it is built with</span>

<img src="images/tables/eureka-internals/what-it-is-built-with.webp" width="700" alt="Table: What it is built with (REST API under /eureka/, Calls to the registry, Caches, JSON and XML, Dashboard)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: What it is built with -->
| Part                    | Technology                                                                                     |
|-------------------------|------------------------------------------------------------------------------------------------|
| REST API under `/eureka/` | Jersey 3, running as a filter in the same Tomcat as the rest of the application              |
| Calls to the registry   | Spring's `RestClient` with Apache HttpClient 5 in the services; Jersey with HttpClient 4 in the nodes |
| Caches                  | Guava's `LoadingCache` and a `ConcurrentHashMap`                                               |
| JSON and XML            | Jackson and XStream                                                                            |
| Dashboard               | a Spring MVC controller (`EurekaController`) with FreeMarker templates and Bootstrap            |

</details>

The dashboard is plain HTML that the server builds for each request. It doesn't refresh itself, so reload the page to see
changes. To change its look, put your own copies of the templates under `templates/eureka/` on the classpath.
