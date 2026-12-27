# <span style="color:hsl(201,80%,58%)">Spring Boot Admin internals</span>

Spring Boot Admin (SBA) keeps a diary for each instance: "registered", "is now UP", "these endpoints were found". Nothing
in it is ever overwritten. What you see on the dashboard is the sum of these entries, and every part of SBA works by
reacting to the next one.

You don't need this page to use the dashboard; the [admin-server README](../README.md) is enough for that. It helps when
an instance doesn't show up, when you want to replace a part, or when you are curious how such a tool is built. It was
checked against the sources of SBA 4.1.5 (as of 2026).

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/sba-internals/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. [The diary: state as a list of events](#sba-internals-2)
2. [From the registry to the first status](#sba-internals-3)
3. [Staying up to date](#sba-internals-4)
4. [How SBA calls a service](#sba-internals-5)
5. [How the browser gets its data](#sba-internals-6)
6. [Ideas to take with you](#sba-internals-7)
7. [Reference](#reference)
    - 7.1 [Which class does what](#sba-internals-1)
    - 7.2 [What it is built with](#sba-internals-8)

<a id="sba-internals-2"></a>

<a id="1-the-diary-state-as-a-list-of-events"></a>
## <span style="color:hsl(20,80%,58%)">1. <a name="h-01-the-diary-state-as-a-list-of-events"><img src="images/icons/heading/sba-internals/01-the-diary-state-as-a-list-of-events.svg" height="36" align="middle" alt="The diary: state as a list of events"></a></span>

Most programs store the current state and overwrite it. SBA stores what happened, and works out the state from that. The
technique is called **event sourcing**. These are the events of one instance:

<img src="images/tables/sba-internals/the-diary-state-as-a-list-of-events.webp" width="700" alt="Table: The diary: state as a list of events (InstanceRegisteredEvent, InstanceRegistrationUpdatedEvent, InstanceStatusChangedEvent, InstanceEndpointsDetectedEvent, InstanceInfoChangedEvent, InstanceDeregisteredEvent)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: The diary: state as a list of events -->
| Event                              | Written when                                                  |
|------------------------------------|---------------------------------------------------------------|
| `InstanceRegisteredEvent`          | the instance was found for the first time                     |
| `InstanceRegistrationUpdatedEvent` | its URLs or metadata have changed                             |
| `InstanceStatusChangedEvent`       | its status has changed, for example from `UP` to `DOWN`       |
| `InstanceEndpointsDetectedEvent`   | SBA has found out which actuator endpoints it has             |
| `InstanceInfoChangedEvent`         | `/actuator/info` returned something new                       |
| `InstanceDeregisteredEvent`        | it is gone from the registry                                  |

</details>

If nothing has changed, nothing is written. A health check that says `UP` again leaves no trace.

This has two advantages. The history comes for free: the *Journal* page simply shows the events. And the parts of SBA
don't need to know each other. Each one subscribes to the events and picks those that concern it:

<img src="images/diagrams/sba-internals-01-the-diary-state-as-a-list-of-events.jpg" width="983" alt="The diary: state as a list of events">

The store is in memory and keeps the last 100 events of each instance. After a restart of `admin-server` the Journal is
empty, and all instances are found again.

**Two changes at the same time.** Each event has a version number. If a health check and the discovery both want to
write version 7, the second one is refused. It reads the new state and tries again (**optimistic locking**).

**Which entry belongs to which instance?** The id of an instance is made from its health URL: the first 12 characters of
the SHA-1 hash. So a service that restarts at the same address continues its diary. If the address changes, or only
`http` to `https`, it is a new instance.

<a id="sba-internals-3"></a>

<a id="2-from-the-registry-to-the-first-status"></a>
## <span style="color:hsl(80,80%,50%)">2. <a name="h-02-from-the-registry-to-the-first-status"><img src="images/icons/heading/sba-internals/02-from-the-registry-to-the-first-status.svg" height="36" align="middle" alt="From the registry to the first status"></a></span>

SBA knows an instance from Eureka. Each time the Eureka client has refreshed its list, SBA compares it with the
instances it already has:

<img src="images/diagrams/sba-internals-02-from-the-registry-to-the-first-status.jpg" width="1000" alt="From the registry to the first status">

SBA takes the health URL from the entry in the registry, here `https://127.0.0.1:8082/actuator/health`, together with the
metadata that contains the login.

From here on, nobody calls the next step. Each part waits for the event of the part before:

<img src="images/diagrams/sba-internals-03-from-the-registry-to-the-first-status.jpg" width="1000" alt="From the registry to the first status">

The list of endpoints decides which pages the instance gets: without `caches` in it, there is no *Caches* page. If
`/actuator` can't be read, SBA tries the known endpoints one by one with an `OPTIONS` request.

**Pages are missing although the instance is `UP`?** The endpoints are looked up only when the status or the registration
changes, not regularly. If that one attempt failed, the pages stay away until the next change.

<a id="sba-internals-4"></a>

<a id="3-staying-up-to-date"></a>
## <span style="color:hsl(300,70%,60%)">3. <a name="h-03-staying-up-to-date"><img src="images/icons/heading/sba-internals/03-staying-up-to-date.svg" height="36" align="middle" alt="Staying up to date"></a></span>

Health and info can change without any event, so SBA also asks for them regularly. Two settings control this, and they
work together in a way that surprises:

- The **interval** (`status-interval`, 10 s) says how often SBA looks through its instances.
- The **lifetime** (`status-lifetime`, 10 s) says how long a result counts as fresh. Fresh ones are skipped.

The lifetime starts when the answer arrives, a few milliseconds after the check began. So when SBA looks again exactly 10
seconds later, the last result is still a few milliseconds too fresh, and the instance is skipped. **With the default
values, each instance is therefore checked every 20 seconds, not every 10.** For info it is every 2 minutes instead of
one. We measured it with SBA's own `StatusUpdateTrigger`:

<img src="images/tables/sba-internals/staying-up-to-date.webp" width="700" alt="Table: Staying up to date (10 s, 10 s)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Staying up to date -->
| Interval | Lifetime | Checks at                       |
|----------|----------|---------------------------------|
| 10 s     | 10 s     | 0, 20, 40, 60 s                 |
| 10 s     | 9 s      | 0, 10, 20, 30, 40, 50, 60 s     |

</details>

If you want the interval you configured, make the lifetime a little shorter.

**What the answer means.** `UP` and `DOWN` are what the service says about itself. An error status without such an answer,
for example `403`, counts as `DOWN`. No answer at all is `OFFLINE`. SBA gives up waiting one second before the interval is
over, so after 9 seconds.

**An instance that is `OFFLINE` is checked as often as any other.** The settings `status-max-backoff` and
`info-max-backoff` sound as if they slowed that down. They only matter when the checking loop itself breaks.

All settings are listed in the [README](../README.md#polling).

<a id="sba-internals-5"></a>

<a id="4-how-sba-calls-a-service"></a>
## <span style="color:hsl(165,80%,45%)">4. <a name="h-04-how-sba-calls-a-service"><img src="images/icons/heading/sba-internals/04-how-sba-calls-a-service.svg" height="36" align="middle" alt="How SBA calls a service"></a></span>

Health checks and the pages you open use the same HTTP client, `InstanceWebClient`. Each request passes through a chain
of small filters, and each of them does one thing:

<img src="images/tables/sba-internals/how-sba-calls-a-service.webp" width="700" alt="Table: How SBA calls a service (0, 10, 20, 30, 40, 50, 100, 200)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: How SBA calls a service -->
| Order | Filter                    | What it does                                                                                       |
|-------|---------------------------|----------------------------------------------------------------------------------------------------|
| 0     | headers                   | adds the login: from the metadata, otherwise the default ([README](../README.md#sba-to-services))   |
| 10    | endpoint URL              | turns `health` into the full address for this instance                                             |
| 20    | `Accept` header           | asks for the JSON format of the actuator                                                           |
| 30    | old endpoints             | converts answers of Spring Boot 1                                                                  |
| 40    | log file                  | accepts plain text for `logfile`                                                                   |
| 50    | cookies                   | keeps the cookies of each instance apart                                                           |
| 100   | retry                     | repeats a failed request; off by default                                                           |
| 200   | timeout                   | gives up after 10 s                                                                                |

</details>

To send something else, such as a token, you only add a bean of the type `HttpHeadersProvider`. The first filter picks
it up.

Below the filters is Spring Boot's normal `WebClient`. That's why one property is enough to give SBA its
[certificate](../README.md#https).

<a id="sba-internals-6"></a>

<a id="5-how-the-browser-gets-its-data"></a>
## <span style="color:hsl(45,80%,50%)">5. <a name="h-05-how-the-browser-gets-its-data"><img src="images/icons/heading/sba-internals/05-how-the-browser-gets-its-data.svg" height="36" align="middle" alt="How the browser gets its data"></a></span>

The dashboard is a JavaScript application. It loads the list of applications once. After that it keeps a connection open,
and `admin-server` sends each change through it (**server-sent events**):

<img src="images/diagrams/sba-internals-04-how-the-browser-gets-its-data.jpg" width="714" alt="How the browser gets its data">

So the browser doesn't ask for the status again and again. If the dashboard seems frozen behind a proxy, check whether
the proxy holds such responses back or closes the connection.

Pages such as *Metrics* show data that SBA doesn't have. It gets them from the service, as a go-between:

<img src="images/diagrams/sba-internals-05-how-the-browser-gets-its-data.jpg" width="1000" alt="How the browser gets its data">

The browser never talks to a service. It neither needs a network connection to it nor sees its password. The other side
of the coin: whoever is logged in to `admin-server` can do everything that `admin-server` may do. Changes, such as a new
log level, take the same way as a `POST`. That makes its login the one that counts
([security](../README.md#security)).

When it doesn't work, the status tells you where it failed:

<img src="images/tables/sba-internals/when-it-doesn-t-work-the-status-tells-you-where-it.webp" width="700" alt="Table: When it doesn't work, the status tells you where it failed (404, 503, 504, 502)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: When it doesn't work, the status tells you where it failed -->
| Status | Meaning                                             |
|--------|-----------------------------------------------------|
| `404`  | the instance doesn't have this endpoint             |
| `503`  | SBA doesn't know an instance with this id           |
| `504`  | the service didn't answer in time                   |
| `502`  | the connection to the service failed                |

</details>

There is also `/applications/{name}/actuator/…`, which sends a request to all instances of a service at once. SBA uses it,
for example, to change a log level everywhere.

<a id="sba-internals-7"></a>

<a id="6-ideas-to-take-with-you"></a>
## <span style="color:hsl(260,60%,65%)">6. <a name="h-06-ideas-to-take-with-you"><img src="images/icons/heading/sba-internals/06-ideas-to-take-with-you.svg" height="36" align="middle" alt="Ideas to take with you"></a></span>

<img src="images/tables/sba-internals/ideas-to-take-with-you.webp" width="700" alt="Table: Ideas to take with you (Event sourcing, Snapshot, Publish and subscribe, Optimistic locking, Chain of responsibility, Reverse proxy, Adapter)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Ideas to take with you -->
| Idea                      | In SBA                                                                             | What it is good for                                |
|---------------------------|------------------------------------------------------------------------------------|----------------------------------------------------|
| Event sourcing            | the diary of each instance ([1](#sba-internals-2))                                  | history, and a state you can always explain        |
| Snapshot                  | the latest state is kept ready, so the events needn't be added up for each request | fast reading                                       |
| Publish and subscribe     | checks, browser and notifications react to events ([1](#sba-internals-2))           | parts can be added without changing the others     |
| Optimistic locking        | a version number per event ([1](#sba-internals-2))                                  | no locks, and no lost changes                      |
| Chain of responsibility   | the filters of the HTTP client ([4](#sba-internals-5))                              | login, timeout and retry stay separate             |
| Reverse proxy             | the browser goes through `admin-server` ([5](#sba-internals-6))                     | passwords and certificates stay on the server      |
| Adapter                   | an entry of any registry becomes a `Registration` ([2](#sba-internals-3))           | works with Eureka, Kubernetes and others           |

</details>

One more is easy to miss: **SBA only watches.** No request of a user passes through it, so nothing breaks when it is down.

And nearly every part is a bean that steps aside when you declare your own. To change how ids are made or how endpoints
are found, you write one bean and leave SBA alone.

<a id="reference"></a>

<a id="7-reference"></a>
## <span style="color:hsl(120,60%,45%)">7. <a name="h-07-reference"><img src="images/icons/heading/sba-internals/07-reference.svg" height="36" align="middle" alt="Reference"></a></span>

<a id="sba-internals-1"></a>

### <span style="color:hsl(20,80%,58%)">7.1 Which class does what</span>

<img src="images/tables/sba-internals/which-class-does-what.webp" width="860" alt="Table: Which class does what (InstanceDiscoveryListener, EurekaServiceInstanceConverter, InstanceRegistry, Instance, InMemoryEventStore, SnapshottingInstanceRepository, StatusUpdateTrigger, EndpointDetectionTrigger, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Which class does what -->
| Class                                                                 | Job                                                             |
|-----------------------------------------------------------------------|-----------------------------------------------------------------|
| `InstanceDiscoveryListener`                                           | compares the registry with the known instances                  |
| `EurekaServiceInstanceConverter`                                      | turns an entry of Eureka into a `Registration`                  |
| `InstanceRegistry`                                                    | registers and deregisters. Not Eureka's class of the same name  |
| `Instance`                                                            | the state of one instance; never changed, only replaced         |
| `InMemoryEventStore`                                                  | the diary; also tells the subscribers about new events          |
| `SnapshottingInstanceRepository`                                      | the latest state of every instance                              |
| `StatusUpdateTrigger`, `EndpointDetectionTrigger`, `InfoUpdateTrigger` | decide when to check                                           |
| `StatusUpdater`, `EndpointDetector`, `InfoUpdater`                    | do the check                                                    |
| `IntervalCheck`                                                       | the regular checks, with interval and lifetime                  |
| `InstanceWebClient`, `InstanceExchangeFilterFunctions`                | the HTTP client and its filters                                 |
| `ApplicationsController`, `InstancesController`                       | the data for the browser, as JSON and as event stream           |
| `InstancesProxyController`, `InstanceWebProxy`                        | pass requests on to a service                                   |
| `UiController`                                                        | the page itself, with your settings                             |

</details>

<a id="sba-internals-8"></a>

### <span style="color:hsl(80,80%,50%)">7.2 What it is built with</span>

<img src="images/tables/sba-internals/what-it-is-built-with.webp" width="700" alt="Table: What it is built with (Server, Page templates, User interface, Data in the browser, Charts, Shared event store)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: What it is built with -->
| Part                 | Technology                                                                                              |
|----------------------|---------------------------------------------------------------------------------------------------------|
| Server               | Spring WebFlux and Reactor on Netty. SBA also runs on Spring MVC, but this repo uses WebFlux            |
| Page templates       | Thymeleaf, for the first page, the login page, and the files with your settings and colours             |
| User interface       | Vue 3 and TypeScript, styled with Tailwind CSS and PrimeVue                                             |
| Data in the browser  | axios for normal requests, `EventSource` for the event stream, RxJS for repeated ones                   |
| Charts               | Chart.js, and D3 for shapes                                                                             |
| Shared event store   | Hazelcast, if you run several `admin-server` instances. Not used here                                   |

</details>

The user interface comes ready-made inside a jar, so you don't need Node.js, not even to
[add your own pages](sba-ui-customization.md#ui-customization-7).
