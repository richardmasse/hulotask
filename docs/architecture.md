**English** | [Français](fr/architecture.md)

# Architecture

```mermaid
flowchart LR
    UI[Angular console] -- REST + SSE --> Proxy[Nginx]
    Proxy --> API[Spring Boot API]
    Apps[Spring Boot apps<br/>hulotask-job starter] -- long poll / heartbeat / logs / complete --> API
    API --> Coordinator
    Scheduler[Scheduler] --> Coordinator
    Dispatcher --> Coordinator
    Coordinator --> DB[(PostgreSQL)]
    Queue[Task queue<br/>SKIP LOCKED + leases] --> DB
    Builtin[Built-in agent<br/>shell / http] --> Queue
    API --> Queue
    Reaper --> Coordinator
    Coordinator -- after commit --> Events[Event bus] -- SSE --> UI
```

## Control plane and agents

The server never waits for a task. It is a state machine over the database:

- **Coordinator**: every transition (start, task settled, subflow finished, cancel) runs in its own transaction that locks exactly one execution row. Transitions of one execution are serialized across threads and server instances; different executions progress in parallel. Effects on other executions (starting a subflow, notifying a parent) run after commit, so two execution locks are never held together and parent/child deadlocks are impossible.
- **Event-driven DAG**: when a task settles, its descendants whose dependencies are all settled become `READY` immediately (or `SKIPPED`, cascading). A slow branch never delays an independent one.
- **Task queue**: workers claim `READY` tasks of their worker group with `SELECT … FOR UPDATE SKIP LOCKED` (indexed on `status, worker_group, ready_at`). A claim is a lease renewed by heartbeat. Retries are scheduled by setting `ready_at` in the future; `forEach` iterations are queued one by one.
- **Agents**: the built-in agent (shell, http, group `default`) runs in the server process; applications run the SDK agent and talk to `/api/agent/v1` with an agent token (stored as a SHA-256 hash, managed in the console, see [agents](agents.md)). Both use the same queue, leases and heartbeats; waiting workers are woken by in-process signals, not by polling the database.
- **Dispatcher**: starts queued executions within `max-active-executions` and per-workflow `concurrency`, with one projection query and one aggregate per pass. Woken on enqueue/finish.
- **Scheduler**: one tick per second reads only due rows (`next_fire <= now`, indexed) for workflow crons and named schedules. Occurrences carry a unique `occurrence_key`, so concurrent schedulers cannot queue the same slot twice.
- **Reaper**: fails attempts whose lease expired (worker lost) or that outlived their timeout, settles subflows, and finalizes executions left unfinished by a crash. Every action is an idempotent coordinator transition.

## Data

- Definitions are YAML. Validation rejects unknown fields, types, references, parameters and cycles; errors name the task (`taskId`) so the designer highlights the node.
- Executions snapshot the resolved definition (references and job defaults expanded) and inputs. Snapshots are compiled once and cached by SHA-256.
- Logs are an append-only table (`task_log`); writing a log never touches the task row, so logging never conflicts with transitions.
- Flyway manages the schema (`db/migration/{h2,postgresql}`). V1 also upgrades a 0.1 database in place (columns, log migration, interrupted runs). V5, written in Java, copies the tasks of the removed library into the workflows that used them; the `task_definition` table stays in place, unused. V6 creates the `agent_token` table and V7, in Java, imports the tokens of the former `HULOTASK_AGENT_TOKENS` setting.

Status transitions — execution: `QUEUED → RUNNING → SUCCESS | FAILED | CANCELLED`; task: `PENDING → READY → RUNNING → SUCCESS | FAILED | SKIPPED | CANCELLED` (a failed attempt with retries left returns to `READY`).

## Authentication

- Console users sign in with a password (PBKDF2 hashes) or through an OpenID Connect provider ([SSO](sso.md)); both open the same 8-hour HttpOnly session cookie, of which only a hash is stored.
- Automation uses the administrator `X-API-Key`; applications use agent tokens.
- Permissions are grants on a workflow, a namespace or everything, checked by the server on every call ([users](users-tasks-designer.md), [namespaces](namespaces.md)).

## Console

- Live updates through Server-Sent Events (`/api/stream`), filtered by permissions; log chunks are streamed only to viewers of that execution. A slow poll remains as a safety net (and for API-key sessions).
- The designer edits the YAML model directly: palette (built-in types, application jobs with online status, plugins, subflows), drag and drop, links drawn port to port with success/failure/always modes, generated property forms (JSON Schema), undo/redo, copy/paste, multi-select, layered auto-layout, minimap, live server validation. Node positions are saved separately (`workflow.layout`).
- The same canvas shows executions live: statuses, retries, progress bars, logs per node.

## Plugins

`PluginManager` loads each jar of the plugins directory in its own class loader, which sees only the JDK and `plugin-api`. Installed types join the built-in ones and run on the built-in agent, with the same timeouts, retries, cancellation and logs. See [plugins](plugins.md).

## Server packages

The server code is in `io.hulotask.server`, one package per domain; tests follow the same layout.

| Package | Contents |
| --- | --- |
| `api` | Workflow and execution REST API, error responses |
| `workflow` | Definitions: model, YAML validation, expressions |
| `execution` | Executions, task runs and logs (entities, repositories) |
| `engine` | `Engine` facade, `Coordinator`, `Dispatcher`, task queue, built-in agent, event bus |
| `agent` | Agent protocol, connected instances, tokens, published jobs |
| `task` | Built-in task types (`TaskPlugin`, shell, HTTP) and their catalogue |
| `plugins` | Installed plugin jars |
| `schedule` | Schedules and their links to workflows |
| `namespace` | Namespaces and naming rules |
| `security` | Users, sessions, permissions, SSO, secret encryption |
| `migration` | Flyway migrations written in Java |
