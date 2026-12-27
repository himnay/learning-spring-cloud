# <span style="color:hsl(201,80%,58%)">Customizing the Spring Boot Admin UI</span>

You can change the title, logo and colours of the dashboard, add links, and even add pages of your own, without touching
the source of Spring Boot Admin (SBA). There are four ways to do it. Take the first one that does the job:

<img src="images/tables/sba-ui-customization/customizing-the-spring-boot-admin-ui.webp" width="700" alt="Table: Customizing the Spring Boot Admin UI (1, 2, 3, 4)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Customizing the Spring Boot Admin UI -->
| Level | What you write             | Good for                                         | After an SBA upgrade          |
|-------|----------------------------|--------------------------------------------------|-------------------------------|
| 1     | properties                 | title, logo, colours, links to other tools       | keeps working                 |
| 2     | a CSS file                 | small changes the properties don't offer         | check it                      |
| 3     | a JavaScript file          | your own pages, and tabs for an instance         | keeps working (public API)    |
| 4     | copies of SBA's templates  | everything else                                  | make new copies               |

</details>

None of this is used in this repo; the examples are ready to copy. The [admin-server README](../README.md) explains the
module itself. This page was checked against the sources of SBA 4.1.5 (as of 2026).

<a id="table-of-contents"></a>

## <span style="color:hsl(151,80%,58%)"><a name="h-00-table-of-contents"><img src="images/icons/heading/sba-ui-customization/00-table-of-contents.svg" height="36" align="middle" alt="Table of contents"></a></span>

1. [How the page is put together](#ui-customization-1)
2. [Level 1: properties](#ui-customization-2)
3. [Colours and logo](#ui-customization-3)
4. [Hiding pages](#ui-customization-4)
5. [Links to other tools](#ui-customization-5)
6. [Level 2: a CSS file](#ui-customization-6)
7. [Level 3: your own pages](#ui-customization-7)
8. [Level 4: replacing templates](#ui-customization-8)
9. [When it doesn't work](#ui-customization-10)

<a id="ui-customization-1"></a>

<a id="1-how-the-page-is-put-together"></a>
## <span style="color:hsl(20,80%,58%)">1. <a name="h-01-how-the-page-is-put-together"><img src="images/icons/heading/sba-ui-customization/01-how-the-page-is-put-together.svg" height="36" align="middle" alt="How the page is put together"></a></span>

The dashboard is a finished JavaScript application inside a jar. Follow the browser while it loads, and you see where
each level comes in:

<img src="images/diagrams/sba-ui-customization-01-how-the-page-is-put-together.jpg" width="781" alt="How the page is put together">

Your files come last. So your styles win over those of SBA, and your script finds the application ready.

The server looks for these files once, at startup, and writes each one to the log:
`Loaded Spring Boot Admin UI Extension: …`.

<a id="ui-customization-2"></a>

<a id="2-level-1-properties"></a>
## <span style="color:hsl(80,80%,50%)">2. <a name="h-02-level-1-properties"><img src="images/icons/heading/sba-ui-customization/02-level-1-properties.svg" height="36" align="middle" alt="Level 1: properties"></a></span>

Everything is under `spring.boot.admin.ui`. An example for
[application.yml](../src/main/resources/application.yml):

```yaml
spring:
  boot:
    admin:
      ui:
        title: Learning Spring Cloud
        brand: '<img src="assets/img/icon-spring-boot-admin.svg"><span>Learning Admin</span>'
        external-views:
          - label: Eureka
            url: https://localhost:8761
            order: 2000
        enable-toasts: true
        poll-timer:
          memory: 5000
```

<img src="images/tables/sba-ui-customization/level-1-properties.webp" width="855" alt="Table: Level 1: properties (title, brand, login-icon, favicon, favicon-danger, theme.color, theme.palette.*, theme.background-enabled, view-settings, external-views, poll-timer.cache, .datasource, .gc, .process, …)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Level 1: properties -->
| Property                                                  | Default               | What it does                                                     |
|-----------------------------------------------------------|-----------------------|------------------------------------------------------------------|
| `title`                                                   | `Spring Boot Admin`   | title in the browser tab                                         |
| `brand`                                                   | logo and name         | top left on the page, as HTML                                    |
| `login-icon`, `favicon`, `favicon-danger`                 | SBA's own images      | the last one is shown while an instance is down                  |
| `theme.color`, `theme.palette.*`, `theme.background-enabled` | green-blue, on     | [colours](#ui-customization-3)                                   |
| `view-settings`                                           | all on                | [hides pages](#ui-customization-4)                               |
| `external-views`                                          | none                  | [links in the menu](#ui-customization-5)                         |
| `poll-timer.cache`, `.datasource`, `.gc`, `.process`, `.memory`, `.threads` | 2500 ms | how often an open page refreshes its charts        |
| `poll-timer.threaddump`, `.logfile`                       | 1000 ms               | the same for these two pages                                     |
| `available-languages`                                     | all                   | for example `[en, de]`                                           |
| `enable-toasts`                                           | `false`               | a small message when a status changes                            |
| `browser-notification-timeout`                            | 5 s                   | how long a desktop notification stays                            |
| `hide-instance-url`, `disable-instance-url`               | `false`               | don't show the address of an instance, or show it without a link |
| `remember-me-enabled`                                     | `true`, here `false`  | the checkbox on the login page                                   |
| `public-url`                                              | the context path      | the address from outside, if there is a proxy in front           |
| `cache.max-age`, `cache.no-cache`                         | 1 h, `false`          | how long the browser keeps the files                             |

</details>

<a id="ui-customization-3"></a>

<a id="3-colours-and-logo"></a>
## <span style="color:hsl(300,70%,60%)">3. <a name="h-03-colours-and-logo"><img src="images/icons/heading/sba-ui-customization/03-colours-and-logo.svg" height="36" align="middle" alt="Colours and logo"></a></span>

**Colours.** The whole application uses one colour in ten shades, from 50 (light) to 900 (dark). Set your own shades, and
everything follows:

```yaml
spring.boot.admin.ui:
  theme:
    color: "#4F46E5"        # the browser's own bar, on a phone
    palette:                # indigo
      50: "#EEF2FF"
      100: "#E0E7FF"
      200: "#C7D2FE"
      300: "#A5B4FC"
      400: "#818CF8"
      500: "#6366F1"
      600: "#4F46E5"
      700: "#4338CA"
      800: "#3730A3"
      900: "#312E81"
```

The keys are plain numbers. With `shade500` the application doesn't start: `No setter found for property: shade500`.

**Your own logo.** Put the image into
`src/main/resources/META-INF/spring-boot-admin-server-ui/assets/img/`, and use it as `assets/img/logo.svg` in `brand`,
`login-icon` or `favicon`.

It has to be under `assets/`, because the login page is shown to people who aren't logged in yet.
[`SecurityConfig`](../src/main/java/com/learning/discovery/admin/config/SecurityConfig.java) opens only that folder for
them. An image from anywhere else would be missing there.

<a id="ui-customization-4"></a>

<a id="4-hiding-pages"></a>
## <span style="color:hsl(165,80%,45%)">4. <a name="h-04-hiding-pages"><img src="images/icons/heading/sba-ui-customization/04-hiding-pages.svg" height="36" align="middle" alt="Hiding pages"></a></span>

There are two kinds of pages, and they are hidden in different ways.

**The pages in the menu at the top** are hidden with `view-settings`. The names are `applications`, `wallboard`, `journal`
and `about`:

```yaml
spring.boot.admin.ui:
  view-settings:
    - name: wallboard
      enabled: false
```

**The pages of an instance,** such as *Heap Dump*, don't listen to this setting. Each one appears when the instance has
the matching endpoint. That's why only `gateway-service` has a *Gateway* page. The exception is *Details*
(`instances/details`), which every instance has and `view-settings` can hide.

So to get rid of *Heap Dump*, take `heapdump` out of `management.endpoints.web.exposure.include` in the service. That is
the better way anyway: a page that is only hidden can still be reached by its address.
[Q9](../README.md#qa-heapdump-click-production) explains why you may want to do that in production.

<a id="ui-customization-5"></a>

<a id="5-links-to-other-tools"></a>
## <span style="color:hsl(45,80%,50%)">5. <a name="h-05-links-to-other-tools"><img src="images/icons/heading/sba-ui-customization/05-links-to-other-tools.svg" height="36" align="middle" alt="Links to other tools"></a></span>

Each entry of `external-views` becomes a link in the menu:

```yaml
spring.boot.admin.ui:
  external-views:
    - label: Eureka
      url: https://localhost:8761
      order: 2000                 # after the built-in entries
    - label: Tools                # without an address of its own: a drop-down menu
      order: 2100
      children:
        - label: Zipkin
          url: http://localhost:9411/zipkin/
```

With `iframe: true` the other page opens inside the dashboard. It must allow that, and pages with Spring Security, like
our Eureka dashboard, don't (`X-Frame-Options: DENY`).

A **service** can change how it is shown, too, with entries in its `eureka.instance.metadata-map`:

- `tags.environment: local` shows a small label next to its name. The services here do that.
- `hide-url: "true"` or `disable-url: "true"` do the same as the two properties above, for this instance only.

<a id="ui-customization-6"></a>

<a id="6-level-2-a-css-file"></a>
## <span style="color:hsl(260,60%,65%)">6. <a name="h-06-level-2-a-css-file"><img src="images/icons/heading/sba-ui-customization/06-level-2-a-css-file.svg" height="36" align="middle" alt="Level 2: a CSS file"></a></span>

Put a `.css` file into the folder for extensions, and SBA loads it after its own styles:

```css
/* src/main/resources/META-INF/spring-boot-admin-server-ui/extensions/custom/custom.css */
.navbar { box-shadow: none; }
```

Use this only for what the properties can't do. SBA may rename its CSS classes in any version, so look at the result after
each upgrade. The login page doesn't load your file.

<a id="ui-customization-7"></a>

<a id="7-level-3-your-own-pages"></a>
## <span style="color:hsl(120,60%,45%)">7. <a name="h-07-level-3-your-own-pages"><img src="images/icons/heading/sba-ui-customization/07-level-3-your-own-pages.svg" height="36" align="middle" alt="Level 3: your own pages"></a></span>

A JavaScript file in the same folder can add pages. You need no build tool and no extra dependency:

```text
src/main/resources/META-INF/spring-boot-admin-server-ui/extensions/custom/
├── index.js        the script
├── custom.css      optional
└── routes.txt      the addresses of your pages, one per line, such as /custom
```

`routes.txt` is for the reload button. The address `/custom` exists only in the browser. With this file the server knows
that it has to answer it with the dashboard, and not with a `404`.

The script calls `SBA.use` and gets the `viewRegistry`, where all pages are registered. This one adds a page to the menu,
and a tab to every instance that has the `caches` endpoint, here `order-service`:

```js
const { h, ref, onMounted } = Vue;

SBA.use({
  install({ viewRegistry }) {
    viewRegistry.addView({
      name: 'custom',
      path: '/custom',
      label: 'Team page',
      order: 1000,
      component: { setup: () => () => h('div', { class: 'p-4' }, 'Runbooks, on-call, links') },
    });

    viewRegistry.addView({
      parent: 'instances',                                             // makes it a tab of an instance
      path: 'cache-stats',
      label: 'Cache stats',
      group: 'data',
      order: 950,
      isEnabled: ({ instance }) => instance.hasEndpoint('caches'),     // only where it makes sense
      component: {
        props: { instance: { type: Object, required: true } },
        setup(props) {
          const caches = ref(null);
          onMounted(async () => {
            caches.value = (await props.instance.axios.get('actuator/caches')).data;
          });
          return () => h('pre', { class: 'p-4 text-sm' }, JSON.stringify(caches.value, null, 2));
        },
      },
    });
  },
});
```

The interesting line is `instance.axios.get('actuator/caches')`. It doesn't call `order-service`. It calls
`admin-server`, which adds the login and the certificate and passes the request on
([how the browser gets its data](sba-internals.md#sba-internals-6)). So your page needs no password.

<img src="images/tables/sba-ui-customization/level-3-your-own-pages.webp" width="700" alt="Table: Level 3: your own pages (path, name, parent, label, group, order, component, isEnabled)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: Level 3: your own pages -->
| Option of `addView`  | Meaning                                                                                              |
|----------------------|------------------------------------------------------------------------------------------------------|
| `path`, `name`       | the address, and a unique name. Without a name, it is made from `parent` and `path`                  |
| `parent`             | `'instances'` for a tab of an instance; leave it out for the menu at the top                         |
| `label`              | the text in the menu                                                                                 |
| `group`              | the section for a tab: `web`, `insights`, `data`, `jvm`, `logging`, `security` or `dependencies`     |
| `order`              | the position; lower numbers come first                                                               |
| `component`          | a Vue 3 component                                                                                    |
| `isEnabled`          | whether to show it                                                                                   |

</details>

`install` also receives `applicationStore`, the list of applications with live updates, and `i18n`, for labels in several
languages.

**A page for your own endpoint.** Write an actuator endpoint in the service (`@Endpoint(id = "teaminfo")`) and add it to
`exposure.include`. SBA finds it by itself, and a tab with `instance.hasEndpoint('teaminfo')` appears where it exists.

**Bigger pages.** For real `.vue` files you need a build, for example with Vite. Don't put your own copy of Vue into the
result; declare it as external and use the global `Vue`. Components from two copies of Vue don't work together.

<a id="ui-customization-8"></a>

<a id="8-level-4-replacing-templates"></a>
## <span style="color:hsl(30,80%,55%)">8. <a name="h-08-level-4-replacing-templates"><img src="images/icons/heading/sba-ui-customization/08-level-4-replacing-templates.svg" height="36" align="middle" alt="Level 4: replacing templates"></a></span>

The page, the login page, and the files with the settings and colours are Thymeleaf templates. Copy them, change them, and
point `spring.boot.admin.ui.template-location` at your copies. This way you can change anything, for example add a notice
to the login page.

The price: the copies contain file names that change with every version of SBA. After each upgrade you have to copy and
change them again.

<a id="ui-customization-10"></a>
<a id="ui-customization-9"></a>

<a id="9-when-it-doesnt-work"></a>
## <span style="color:hsl(340,70%,60%)">9. <a name="h-09-when-it-doesn-t-work"><img src="images/icons/heading/sba-ui-customization/09-when-it-doesn-t-work.svg" height="36" align="middle" alt="When it doesn&#x27;t work"></a></span>

<img src="images/tables/sba-ui-customization/when-it-doesn-t-work.webp" width="700" alt="Table: When it doesn't work (An old version of your file, A new file isn't loaded, Your page is missing, Your page works, but not after a reload, It broke after an upgrade)">

<details><summary>Table as text (to search, copy and use the links)</summary>

<!-- title: When it doesn't work -->
| What you see                                | Why                                                                                                       |
|---------------------------------------------|-----------------------------------------------------------------------------------------------------------|
| An old version of your file                 | The browser keeps the files for an hour. Set `spring.boot.admin.ui.cache.no-cache: true` while you develop |
| A new file isn't loaded                     | SBA looks for files only at startup. Restart, and look for `Loaded Spring Boot Admin UI Extension` in the log |
| Your page is missing                        | Probably an error in your script. Open the browser console and look for the name of your file             |
| Your page works, but not after a reload     | Its address isn't in `routes.txt`                                                                         |
| It broke after an upgrade                   | You used something that isn't part of the API. Safe are only the names on this page                       |

</details>

**What was tested:** with SBA 4.1.3, `admin-server` loaded a script, a CSS file, `routes.txt`, a title and an external link, and delivered
them all to the browser. The colour keys were tried with the settings class of 4.1.5. The two example pages were not opened
in a browser.
