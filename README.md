<p align="right"><b>English</b> | <a href="README.fr.md">Français</a></p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/branding/hulotask-logo-dark.svg">
    <img src="docs/branding/hulotask-logo.svg" alt="Hulotask" width="300">
  </picture>
</p>

<p align="center">
  <strong>The self-hosted job and workflow orchestrator that keeps an eye on the clock.</strong><br>
  Define → Execute → Monitor. Design workflows with the mouse or in YAML, run shell, HTTP, SQL Server Agent,
  file transfers and your own Spring Boot jobs, and watch every run live.
</p>

<p align="center">
  <a href="#quick-start">Quick start</a> ·
  <a href="#features">Features</a> ·
  <a href="docs/architecture.md">Architecture</a> ·
  <a href="docs/plugins.md">Plugins</a> ·
  <a href="#documentation">Documentation</a> ·
  <a href="https://richardmasse.github.io/hulotask/">Website</a>
</p>

<p align="center">
  <img alt="Java 21" src="https://img.shields.io/badge/Java-21-101418?logo=openjdk&logoColor=white">
  <img alt="Spring Boot 3.5" src="https://img.shields.io/badge/Spring%20Boot-3.5-101418?logo=springboot&logoColor=white">
  <img alt="Angular 20" src="https://img.shields.io/badge/Angular-20-101418?logo=angular&logoColor=white">
  <img alt="PostgreSQL" src="https://img.shields.io/badge/PostgreSQL-17-101418?logo=postgresql&logoColor=white">
  <img alt="Docker Compose" src="https://img.shields.io/badge/Docker-Compose-ff8a00?logo=docker&logoColor=white">
  <a href="LICENSE"><img alt="License: Apache 2.0" src="https://img.shields.io/badge/License-Apache%202.0-101418"></a>
</p>

---

## Why Hulotask?

Most teams end up with cron jobs on a server, a few SQL Server Agent jobs, scripts that copy files to an SFTP
server, and batch code buried in business applications. Hulotask puts all of it in **one console**, with dependencies,
retries, schedules, permissions and live logs, without asking your developers to learn a new DSL.

- **No YAML required.** Draw the workflow in the graphical designer; the YAML view stays in sync for code review and Git.
- **Your code, as tasks.** Add one starter to a Spring Boot application, annotate a method with `@HulotaskJob`, and it
  appears in the designer's palette with a form generated from its parameters.
- **Outbound-only agents.** Applications connect to Hulotask by HTTP long poll: no port to open, works behind firewalls,
  scales to any number of instances.
- **Boring, reliable storage.** One PostgreSQL database, `FOR UPDATE SKIP LOCKED` task claims, leases and heartbeats.
  Several Hulotask servers can share it.

## Features

| | |
| --- | --- |
| 🎨 **Graphical designer** | Drag tasks from a palette, link them, edit generated forms. YAML editor with autocompletion (Ctrl+Space) and inline validation; both views stay in sync. |
| 🧩 **Built-in task types** | `shell`, `http`, `subflow` (nested workflows, depth ≤ 8), plus plugin types: **SQL Server Agent jobs** and **file transfers** between folders and SFTP servers. |
| ☕ **Spring Boot jobs** | `hulotask-job-spring-boot-starter`: `@HulotaskJob` methods with typed parameters (JSON Schema derived from the signature), live logs, progress bar, cooperative cancellation. |
| 🔀 **Real DAGs** | `dependsOn` with `success` / `failure` / `always` links, `startWhen: all \| any`, conditions, `forEach` loops, `continueOnFailure`, retries with delay, timeouts, per-workflow concurrency. |
| 🧮 **Expressions** | Sandboxed [JEXL](https://commons.apache.org/proper/commons-jexl/) in commands, URLs, bodies, parameters and conditions: dates (`plusDays(today(), -1)`), text, numbers, `quote()` for safe shell arguments. Checked when the workflow is saved. |
| ⏰ **Schedules** | Cron (5 or 6 fields, IANA time zone), Quartz cron, one-shot, periodic (daily / weekly / monthly with intervals and time windows), at startup. A shared catalogue with a preview of the next occurrences. |
| 📈 **Live monitoring** | Execution timeline per workflow (1 h to 1 month), task timeline, logs streamed over SSE, replay, cancel, backfill, event triggers through the API. |
| 🔌 **Plugins** | Two [ready-made plugins](#available-plugins) (file transfer, SQL Server Agent). Drop a `.jar` in the plugins folder and reload, no restart. Isolated class loader, encrypted passwords in task settings. |
| 🏢 **Namespaces & permissions** | Partition workflows and executions by team or environment. Named users, roles (Reader, Runner, Writer, namespace Administrator, SuperAdmin) and grants on a workflow, a whole namespace or everything, picked from a tree. |
| 🔐 **Single sign-on** | OpenID Connect (Microsoft Entra ID, Google, Keycloak, Okta…) with PKCE; roles mapped from app roles or groups. Password sign-in stays available. |
| 🔑 **Agent tokens** | Created, disabled and revoked in the console, one per application; only a SHA-256 fingerprint is stored. |
| 🌍 **Console** | Angular 20, English and French, light, dark or system theme. |
| 🔁 **API first** | Everything the console does is a REST endpoint (`X-API-Key` for automation), plus a versioned agent protocol. |

## Quick start

Requirements: Docker with Compose (Docker Desktop with Linux containers on Windows and macOS).

```bash
# In a new folder named hulotask. In PowerShell, type curl.exe instead of curl.
curl -fsSLO https://raw.githubusercontent.com/richardmasse/hulotask/main/compose.yaml
curl -fsSL -o .env https://raw.githubusercontent.com/richardmasse/hulotask/main/.env.example
# Edit .env and replace every example secret.
docker compose up -d
```

Open http://localhost:4200 and sign in as `admin` with `HULOTASK_ADMIN_PASSWORD`. PostgreSQL data persists in a named volume; the schema is managed by Flyway.

To upgrade, set `HULOTASK_VERSION` in `.env` to the new version, then run `docker compose up -d`.

Shell commands run **inside the backend container** (built-in agent). The image contains `ssh` and `curl`; mount SSH keys as shown in `compose.yaml`. To use another tool, add it to `backend/Dockerfile` and [build the images](#building-the-images), or disable the built-in agent (`HULOTASK_BUILTIN_AGENT=false`) and run business code in your own applications through the SDK.

### Local or behind a proxy

| Use | Command |
|---|---|
| Local, http://localhost:4200 | `docker compose up -d` |
| Behind a reverse proxy, e.g. `https://apps.example.com/hulotask/` | `docker compose -f compose.yaml -f compose.proxy.yaml up -d` |

The second one also needs [`compose.proxy.yaml`](compose.proxy.yaml), a network shared with the proxy and a few lines of Apache or Nginx configuration: see [behind a reverse proxy](docs/reverse-proxy.md).

### Building the images

To run your own changes, build the images from the source code:

```bash
git clone https://github.com/richardmasse/hulotask.git && cd hulotask
cp .env.example .env              # PowerShell: Copy-Item .env.example .env
# Edit .env and replace every example secret.
docker compose -f compose.yaml -f compose.build.yaml up --build -d
```

The example billing application is not part of the images: see [running the example application](docs/agents.md#running-the-example-application).

## Local development

Requirements: JDK 21+, Maven 3.9+, Node 22.12+.

```powershell
mvn install -DskipTests                       # once, then after each update: builds protocol, SDK and server

# Terminal 1: Hulotask server (H2 file database in backend/data, port 8082)
mvn -pl backend spring-boot:run

# Terminal 2: console
cd frontend; npm ci; npm start

# Terminal 3 (optional): example application publishing jobs
mvn -pl examples/billing-app spring-boot:run
```

Open http://localhost:4200 and sign in as `admin` / `local-development-key`. On a new local database, the agent token `local-development-agent-token` is created for the example application; manage agent tokens in **Applications & jobs > Agent tokens**.

## Publishing jobs from a Spring Boot application

```xml
<dependency>
  <groupId>io.github.richardmasse</groupId>
  <artifactId>hulotask-job-spring-boot-starter</artifactId>
  <version>0.3.0</version>
</dependency>
```

```yaml
hulotask:
  agent:
    url: https://hulotask.example.com
    token: ${HULOTASK_AGENT_TOKEN}          # created in the console: Applications & jobs > Agent tokens
    worker-group: billing             # default: spring.application.name
    max-concurrency: 4                # jobs run at once by this instance
```

```java
@Component
class BillingJobs {
    @HulotaskJob(id = "billing.close-month", name = "Monthly closing", description = "Generates the invoices of the month",
           timeoutSeconds = 1800, retries = 2, concurrency = 1)
    public CloseReport closeMonth(@HulotaskParam("month") YearMonth month,
                                  @HulotaskParam(value = "mode", defaultValue = "SIMULATION") Mode mode,
                                  JobContext ctx) {
        ctx.log("Closing {}", month);       // streamed live to the console
        ctx.progress(50);                   // progress bar in the console
        ctx.checkCancelled();               // cooperative cancellation
        return new CloseReport(...);        // task output (JSON)
    }
}
```

- Parameters are bound by name and converted with Jackson (`YearMonth`, enums, records, lists, `Optional`…). Their JSON Schema is derived from the signature and drives the console's forms.
- The application connects **outbound only** (HTTP long poll): no port to open, works behind firewalls and with any number of instances.
- Leases and heartbeats: if an instance dies, its tasks are retried elsewhere after the lease expires (60 s).
- `id` is what workflows reference; `name` is the label shown in the console; `namespace` (optional, must exist) reserves the job to a [namespace](docs/namespaces.md#application-jobs). With `name` alone, the id is derived from it (`Monthly closing` gives `monthly-closing`).
- The other `@HulotaskJob` attributes are defaults; a workflow can override `timeoutSeconds`, `retries`, `retryDelaySeconds` per task.
- Actuator health indicator `hulotaskAgent` reports the connection state.
- A full example lives in `examples/billing-app`. Tokens, worker groups and leases are described in [agents](docs/agents.md).

In a workflow:

```yaml
- id: close
  type: job
  job: billing.close-month
  params: {month: '${inputs.month}', mode: REAL}   # ${inputs.x}, ${item}, ${execution.id}
```

## Available plugins

Two plugins are already provided, ready to build and install. Their sources are in [`plugins/`](plugins). Their tasks appear in the designer's palette with a generated form.

| Plugin | Task type | What it does |
| --- | --- | --- |
| [File transfer](plugins/file-transfer-plugin) | `transfert-de-fichiers` | Copies files between a folder and an SFTP server, in every direction: name patterns, subfolders, delete or archive the source after copying, password or private-key authentication, server fingerprint check. |
| [SQL Server Agent](plugins/sqlserver-agent-plugin) | `sqlserver-agent` | Starts a SQL Server Agent job (optionally from a given step), waits for its result and copies each step's message into the task's logs. Cancelling the task stops the job. Connections are declared in a settings file and can be limited to some namespaces. |

```powershell
mvn -pl plugins/file-transfer-plugin,plugins/sqlserver-agent-plugin -am package
New-Item -ItemType Directory -Force installed-plugins
Copy-Item plugins/file-transfer-plugin/target/file-transfer-plugin-0.3.0.jar, plugins/sqlserver-agent-plugin/target/sqlserver-agent-plugin-0.3.0.jar installed-plugins/
```

`installed-plugins/` is the folder Docker Compose mounts in the server (`backend/plugins/` in local development). Then open **Plugins** in the console and click **Reload**: no restart is needed. Settings, examples and how to write your own plugin are in [docs/plugins.md](docs/plugins.md).

## YAML reference

```yaml
id: month-end
description: Monthly closing
inputs: {month: '2026-11'}          # defaults; HULOTASK_INPUT_MONTH for shell, ${inputs.month} for jobs
cron: '0 0 2 1 * *'                 # six fields, UTC (or bind named schedules with scheduleIds)
concurrency: 1                      # executions of this workflow at once
tasks:
  - id: extract
    type: shell
    command: ./extract.sh
    timeoutSeconds: 600
    retries: 2
    retryDelaySeconds: 30
  - id: close
    type: job
    job: billing.close-month
    params: {month: '${inputs.month}'}
    dependsOn: [extract]                      # runs if extract succeeds
  - id: alert
    type: http
    url: https://hooks.example.com/alert
    method: POST
    headers: {Content-Type: application/json}
    body: '{"text":"closing failed"}'
    dependsOn: [{task: close, when: failure}] # runs only if close fails
  - id: cleanup
    type: shell
    command: rm -rf work
    dependsOn: [{task: close, when: always}]  # runs in every case
```

- `when`: `success` (default), `failure`, `always`. A failure handled by a `failure`/`always` branch that ran, or tolerated with `continueOnFailure: true`, does not fail the execution.
- `startWhen` (several dependencies): `all` (default) waits for every predecessor and requires every link to be satisfied; `any` starts the task, once, as soon as one link is satisfied. So `any` with `success` links means “as soon as one succeeds”, and `any` with `always` links “as soon as one ends, ok or not”. A skipped predecessor does not count as ended. The other predecessors keep running, and an unhandled failure among them still fails the execution.
- `condition: "inputs.env == 'prod' && dayOfWeek(today()) != 'SUNDAY'"` skips the task when false (see *Expressions* below; the former `inputs.name == value` still compares with the text `value`); a skipped task skips its `success` descendants.
- `forEach: [a, b]` runs the task once per item (`${item}`, `HULOTASK_INPUT_ITEM`), sequentially; retries repeat the whole loop.
- `type: subflow` + `workflow: child` runs another workflow (depth ≤ 8) and waits for it, without holding any thread.

## Expressions

`${...}` in a command, URL, header, body or job/plugin parameter, and the `condition` of a task, are sandboxed
[JEXL](https://commons.apache.org/proper/commons-jexl/) expressions. They read `inputs.x`, `item` (not in conditions) and
`execution.id`, and only call the functions below: no Java class, method, loop or assignment is reachable.

```yaml
command: "export.sh --day ${format(plusDays(today(), -1), 'yyyyMMdd')} --next ${inputs.year + 1}"
params: {file: "report-${format(today(), 'yyyy-MM-dd')}.csv", env: "${upper(inputs.env)}"}
condition: "inputs.env == 'prod' && weekday(today()) <= 5"
```

- Operators: `+ - * / %` (integer division between integers: `${inputs.n / 4.0}` for decimals), `== != < <= > >=`, `&& || !` (or `and or not`),
  `a ? b : c`, `a ?? fallback`, `=~ ['a', 'b']` (in a list, or a regex match). Texts are quoted; a numeric input plus a number is a sum.
- Dates (server time zone): `today()`, `now()`, `date('2026-12-31')`, `date('31/12/2026', 'dd/MM/yyyy')`, `format(d, 'yyyy-MM-dd HH:mm')`
  (French names by default, `format(d, 'MMMM', 'en')`), `plusYears/plusMonths/plusWeeks/plusDays/plusHours/plusMinutes/plusSeconds(d, n)`
  and their `minus…` versions, `year/month/day/hour/minute/dayOfYear(d)`, `dayOfWeek(d)` (`MONDAY`…), `weekday(d)` (1 = Monday),
  `firstDayOfMonth(d)`, `lastDayOfMonth(d)`, `daysBetween(a, b)`.
- Texts and numbers: `upper`, `lower`, `trim`, `substring(s, start[, end])`, `replace(s, a, b)`, `padLeft(s, n[, '0'])`, `number(s)`,
  `size(s)`, `empty(s)`, and `quote(s)`, which quotes a value as one shell argument.
- `${HOME}` and other `${...}` that read no execution variable and call no function stay as written (shell variables).
- Expressions are checked when the workflow is saved (syntax, variables, function names). An expression that fails at run time
  fails the task with its message (a condition fails the task rather than skipping it).
- Shell commands: an expression is written by the workflow's author, but the *values* of inputs come from whoever starts the
  execution. Use `${quote(inputs.x)}` (reliable with `sh`, best effort with `cmd.exe`) or `HULOTASK_INPUT_X` for values you don't control.

## API

Every endpoint accepts a named-user session or the administrator `X-API-Key`. Session mutations require `X-Requested-With: hulotask-console`.

| Action | Endpoint |
| --- | --- |
| List / fetch / save workflows | `GET /api/workflows[?namespace=]`, `GET /api/workflows/{id}`, `POST /api/workflows` `{"yaml", "layout"}` |
| Save designer layout only | `PUT /api/workflows/{id}/layout` |
| Validate (errors carry `taskId`) | `POST /api/workflows/validate` |
| Pause / resume / delete | `PATCH /api/workflows/{id}` `{"enabled":false}`, `DELETE /api/workflows/{id}` |
| Start / event trigger / backfill | `POST /api/workflows/{id}/executions`, `POST /api/triggers/{id}`, `POST /api/workflows/{id}/backfill` |
| Executions | `GET /api/executions`, `GET /api/executions/timeline`, `GET /api/executions/{id}`, `GET /api/executions/{id}/tasks` |
| Cancel / replay | `POST /api/executions/{id}/cancel`, `POST /api/executions/{id}/replay` |
| Live events (SSE) | `GET /api/stream[?execution=id]` |
| Namespaces | `GET /api/namespaces`, `POST /api/namespaces` `{"id","description"}`, `PUT`/`DELETE /api/namespaces/{id}` |
| Task types with JSON Schemas | `GET /api/task-types` |
| Connected applications, delete an obsolete job | `GET /api/agents`, `DELETE /api/jobs/{key}` |
| Agent tokens (super admins) | `GET`/`POST /api/agent-tokens`, `PUT`/`DELETE /api/agent-tokens/{id}`, `POST /api/agent-tokens/{id}/renew` |
| Schedules | `GET`/`POST /api/schedules`, `DELETE /api/schedules/{id}`, `POST /api/schedules/preview` |
| Users (super admins) | `GET`/`POST /api/users`, `PUT /api/users/{username}` |
| Sign-in | `POST /api/auth/login`, `GET /api/auth/me`, `POST /api/auth/logout`, SSO: `GET /api/auth/config`, `/api/auth/sso/login`, `/api/auth/sso/callback` |
| Installed plugins (super admins) | `GET /api/installed-plugins`, `POST /api/installed-plugins/reload`, `POST /api/installed-plugins`, `DELETE /api/installed-plugins/{file}` |

Agent protocol (bearer agent token): `POST /api/agent/v1/{register,poll,heartbeat,deregister}`, `POST /api/agent/v1/tasks/{id}/{logs,complete}`. Messages are defined in the `protocol` module.

## Modules

| Module | Content |
| --- | --- |
| `protocol` | Versioned agent ↔ server messages, no dependencies |
| `backend` | Orchestrator server (API, scheduler, engine, built-in agent) |
| `hulotask-job-spring-boot-starter` | SDK: `@HulotaskJob`, `JobContext`, auto-configured agent |
| `plugin-api` | Interface implemented by plugins, no dependencies |
| `plugins/sqlserver-agent-plugin` | Plugin starting SQL Server Agent jobs |
| `plugins/file-transfer-plugin` | Plugin copying files between folders and SFTP servers |
| `examples/billing-app` | Example application publishing three jobs |
| `frontend` | Angular console: designer, live executions, agents |

## Verification

```powershell
mvn verify                 # server, SDK and end-to-end tests (a real SDK agent against a real server)
cd frontend; npm ci; npm run build
```

## Production boundaries

- Several server instances may share one PostgreSQL database: task claims use `FOR UPDATE SKIP LOCKED`, transitions lock one execution row, scheduled occurrences are deduplicated by a unique key. Concurrency limits (`concurrency`, job `concurrency`, `max-active-executions`) are enforced per instance pass and can be exceeded briefly across instances.
- Delivery is at-least-once: an attempt whose worker disappears is retried after its lease expires. Jobs should be idempotent.
- Built-in shell tasks share the backend container's identity; for untrusted code run the work in your own applications or isolated containers.
- Agent tokens are trusted: any holder may register jobs in any namespace (job names cannot be taken over by another worker group). Give each application its own token so it can be revoked alone. `HULOTASK_AGENT_TOKENS` is no longer read at runtime: the tokens it holds when upgrading are imported once by migration V7 (see [agents](docs/agents.md)).
- Logs are stored in PostgreSQL (append-only table, 1 MB per attempt); retention and external log storage are future work.
- Not yet implemented: secret references, audit trail, Terraform provider, data retention jobs.

## Documentation

Every page exists in English and in French ([`docs/fr`](docs/fr)).

- [Architecture](docs/architecture.md): coordinator, task queue, scheduler, reaper, data model, authentication
- [Applications, jobs and agent tokens](docs/agents.md)
- [Users, names and designer](docs/users-tasks-designer.md)
- [Single sign-on (OpenID Connect)](docs/sso.md)
- [Behind a reverse proxy](docs/reverse-proxy.md)
- [Namespaces](docs/namespaces.md)
- [Schedules, timeline and designer](docs/scheduling-timeline-designer.md)
- [Plugins](docs/plugins.md): file transfer, SQL Server Agent, writing your own

## License

Hulotask is distributed under the [Apache License 2.0](LICENSE).
