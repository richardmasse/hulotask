**English** | [Français](fr/namespaces.md)

# Namespaces

A namespace partitions **workflows** and their **executions**, for example per team (`finance`, `ops`) or per environment (`dev`, `prod`). Every database has the `default` namespace; super admins create others in **Namespaces** in the console or with `POST /api/namespaces`.

## Identifiers and references

- The same id may exist in several namespaces: `finance` and `ops` can both have a `month-end` workflow.
- A workflow declares its namespace in YAML; omitted means `default`:

  ```yaml
  id: month-end
  namespace: finance
  scheduleIds: [nightly]            # schedule shared by every namespace
  tasks:
    - id: extract
      type: shell
      command: ./extract.sh
    - id: close
      type: subflow
      workflow: close-books         # workflow finance.close-books
      dependsOn: [extract]
    - id: notify
      type: subflow
      workflow: shared.notify       # workflow of the "shared" namespace
      dependsOn: [close]
  ```

- References to a workflow (`workflow`) resolve **inside the workflow's namespace**. Write `other.id` to point to another namespace, `default.id` for the default namespace.
- Resources are stored and addressed by their **key**: the plain id in `default` (`month-end`), `namespace.id` elsewhere (`finance.month-end`). URLs use keys: `GET /api/workflows/finance.month-end`, `POST /api/workflows/finance.month-end/executions`. Existing ids, executions, grants and API clients are therefore unchanged by the upgrade.
- Schedules have no namespace: `scheduleIds` holds their plain id, see [schedules](scheduling-timeline-designer.md#creating-and-binding-a-schedule).
- Lists accept `?namespace=`: `/api/workflows`, `/api/executions`, `/api/executions/timeline`. Executions carry a `namespace` field.

## Permissions

Grants accept three kinds of scope; the most specific wins and `NONE` denies:

| Scope | Covers |
| --- | --- |
| `finance.month-end` (or `month-end` in default) | One workflow and its executions |
| `finance.*` | Every workflow and execution of the namespace |
| `*` | Every namespace |

- The Administrator workflow role is granted on a namespace (`finance.*`) or on all of them (`*`), not on a single workflow. See [roles and scopes](users-tasks-designer.md#roles-and-scopes).
- Calling a subflow requires the RUN execution role on it.
- `GET /api/namespaces` lists the namespaces in which the user can see something.

## Lifecycle and limits

- Only an empty namespace (no workflow) can be deleted; `default` cannot. Execution history stays in the database and remains visible to super admins.
- Moving a workflow to another namespace means saving it there (new key) and deleting the old one; past executions keep the old key.
- Grants on a deleted namespace are kept on accounts and apply again if a namespace with the same name is recreated.

## Application jobs

```java
@HulotaskJob(namespace = "finance", id = "close-month", name = "Monthly closing")
```

- Without `namespace`, a job belongs to `default` and is **shared**: every namespace can use it. This is how existing jobs behave.
- The namespace must already exist. Otherwise the application's registration is refused (its log says why) and retried until an administrator creates it.
- `job: close-month` resolves in the workflow's namespace first, then among shared jobs. Use the full key (`finance.close-month`) from another namespace; saving such a workflow requires read access to `finance`.
- Users only see shared jobs and the jobs of the namespaces they can read. Connected applications (worker groups) stay visible to everyone.
- The agent token is not tied to a namespace: an application holding it may publish jobs in any existing namespace.
- Moving from `@HulotaskJob(name = "finance.close-month")` to `namespace = "finance", id = "close-month"` keeps the same key, so workflows keep working. Otherwise, adding a namespace creates a new job and the former one stays in the list, marked **Obsolete**.
- **Applications & jobs** lets super admins and administrators of the job's namespace delete a job that no connected instance publishes any more (`DELETE /api/jobs/{key}`). It is refused while a workflow uses the job, and the answer names the workflows. Execution history is kept.
- Deleting a namespace is refused while a connected application publishes jobs in it; the jobs of disconnected applications are removed with it.

## Giving access to one or more namespaces

In **Users & permissions**, a user's form offers **All namespaces** or **Selected namespaces**. Check the namespaces you want, then set for each the role on workflows and on executions. Selecting namespaces removes the global `*` grant.

**Add a scope** opens a tree: *(All namespaces)*, then each namespace followed by its workflows, indented. Pick a namespace to cover all its workflows, or a single workflow. A grant on a specific workflow wins over its namespace's, which wins over *All namespaces*; **None** denies access. A namespace scope must name an existing namespace (a grant already held on a deleted namespace is kept).
