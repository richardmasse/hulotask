**English** | [Français](fr/users-tasks-designer.md)

# Users, names and workflow design

## Accounts and sessions

On a new database, an `admin` account is created. Its initial password comes from `HULOTASK_ADMIN_PASSWORD`; local development defaults to `local-development-key`. Existing accounts are not reset when the environment value changes. In Compose, set a separate admin password in `.env`. The machine `X-API-Key` remains a full SuperAdmin credential for automation/recovery.

Sign in, then open **Users & permissions** to create users, change passwords, disable accounts and edit grants. Passwords use Spring Security PBKDF2 hashes. Sessions use random HttpOnly, SameSite=Strict cookies with an eight-hour expiry; only token hashes are stored. Cookies use Secure over HTTPS; deploy behind HTTPS before remote use. Session writes require `X-Requested-With: hulotask-console`, added by the console. Account updates revoke sessions immediately. The last enabled SuperAdmin cannot be disabled or demoted. User names contain letters, digits, dots, underscores, hyphens and `@`, so an account can be an e-mail address.

Sign-in can also be delegated to an OpenID Connect provider (Microsoft Entra ID, Google, Keycloak…): see [single sign-on](sso.md).

## Roles and scopes

A grant covers a **scope** (a workflow, a namespace or everything) and gives two roles on it.

| Workflow role | Allows |
| --- | --- |
| None (`NONE`) | Nothing: the workflow is invisible |
| Reader (`READER`) | View the definition (YAML and designer), validate it, view its schedules |
| Writer (`WRITER`) | Also edit and run existing workflows, and bind existing schedules to them. Includes the Runner role on the same scope |
| Administrator (`ADMIN`) | Also create, enable, disable and delete workflows. Granted on a whole namespace (`finance.*`) or on all of them (`*`) |

| Execution role | Allows |
| --- | --- |
| None (`NONE`) | Nothing: executions and logs are invisible |
| Reader (`READER`) | View executions, the timeline, logs and live progress |
| Runner (`RUN`) | Also launch, backfill, cancel and replay |

A **SuperAdmin** account (`SUPER_ADMIN`) can do everything, everywhere, without any grant. Only super admins manage users, namespaces, schedules, plugins and agent tokens.

A grant's scope is a workflow (`finance.month-end`), a whole namespace (`finance.*`) or everything (`*`); the console picks it from a tree, see [namespaces](namespaces.md#giving-access-to-one-or-more-namespaces). The most specific grant replaces both roles of the broader ones; `NONE` denies access. No matching grant means no access.

In the API, `role` is `SUPER_ADMIN` or, for a user, `READER`, `RUN` or `WRITER`: that role only matters when an account is created without `grants`, where it applies to `*`. Explicit empty `grants` deny workflow and execution access.

**Accounts created with the former roles**: when upgrading, the platform administrator becomes SuperAdmin, the Run role on workflows becomes Reader, and Administrator of a single workflow becomes Writer. Administrator of a namespace, or of every namespace, stays Administrator.

Example account body for `POST /api/users`:

```json
{
  "username": "operator",
  "displayName": "Report operator",
  "password": "a-long-test-password",
  "role": "RUN",
  "enabled": true,
  "grants": {
    "report": {"workflowRole": "READER", "executionRole": "RUN"}
  }
}
```

`PUT /api/users/{username}` replaces account details/grants. An empty password keeps the existing hash. Subflow execution rights are checked recursively before manual runs, triggers, backfills, definition saves and replays. Schedules continue as system-owned automation after user permissions change.

## Names, descriptions and ids

Workflows, schedules (name only) and the tasks of a workflow have a `name` (120 characters) and an optional `description` (500). The console asks for the name only; the id is derived from it and shown read-only in the forms and lists: lowercase, without accents, every other character replaced with a hyphen. "Clôture du mois" gives `cloture-du-mois`; the console adds a number when the id is taken.

- **Workflows and schedules**: the id is fixed when they are first saved. Renaming them later changes the name only, so history, rights, schedules and references stay valid. Duplicate the definition under another name to get another id.
- **Tasks inside a workflow**: the id follows the name, and the links of the other tasks are updated.
- **Existing definitions** keep their id, which is displayed until a name is given.
- **YAML**: `id` may be left out when there is a `name`; the server writes the derived id when saving. `dependsOn` and `workflow` keep referring to ids.
- **Application jobs**: `@HulotaskJob(name = "Monthly closing")` without `id` publishes `monthly-closing`.

In the designer each block shows the name, then the description in grey. Without a description of its own, a block shows that of the workflow, job or plugin it runs. Tasks are added by drag and drop only.

## Sharing work between workflows

A task is configured in the workflow that runs it. To reuse a sequence, make it a workflow and call it with a `subflow` task. The former task library (`taskRef`) was removed: when the server is upgraded, its tasks are copied into the workflows that used them.

## Editor and graphical designer

CodeMirror provides YAML coloring, line numbers, indentation, bracket matching, folding and error markers. **Ctrl+Space** opens suggestions; **Tab** accepts and **Esc** dismisses. Suggestions include schema keys, dependency nodes, plugin types, HTTP methods and common commands. Local diagnostics check YAML, duplicate keys and unknown top-level fields. **Validate** checks the complete typed definition and dependency graph on the server. Command hints are curated examples; installed binaries and shell-specific syntax depend on the worker.

The **Designer** builds workflows without YAML: drag tasks from the palette (built-in types, application jobs, plugins, subflows), draw links between ports, and edit properties in forms generated from each type's JSON Schema. Links can trigger on success, failure or always. Undo/redo, copy/paste, multi-select, auto-layout and a minimap are available; validation runs live on the server. Node positions are saved with the workflow. See [schedules, timeline and designer](scheduling-timeline-designer.md#using-the-designer) for shortcuts.

Switching modes preserves inputs, schedules and execution controls. Older inline nodes keep their executable logic. Without the Writer role a definition is read-only, with permissions also enforced by the backend.

## API

- `POST /api/auth/login`: user name and password; sets the session cookie.
- `GET /api/auth/me`, `POST /api/auth/logout`: identity and sign-out.
- `GET /api/auth/config`, `GET /api/auth/sso/login`, `GET /api/auth/sso/callback`: single sign-on with OpenID Connect (see [sso.md](sso.md)).
- `GET /api/users`, `POST /api/users`, `PUT /api/users/{username}`: super admins.

References: [CodeMirror completion](https://codemirror.net/examples/autocompletion/), [Spring Security password storage](https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html).
