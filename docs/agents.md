**English** | [Français](fr/agents.md)

# Applications, jobs and agent tokens

Business applications run their own jobs. They add `hulotask-job-spring-boot-starter`, annotate methods with `@HulotaskJob`, and connect to Hulotask with an **agent token**. Their jobs then appear in the designer's palette, with a form generated from their parameters. See *Publishing jobs from a Spring Boot application* in the [README](../README.md#publishing-jobs-from-a-spring-boot-application) for the code.

## How applications connect

- The application only makes **outbound** HTTP calls (long poll): no port to open, works behind firewalls and with any number of instances.
- Instances of the same application form a **worker group** (`hulotask.agent.worker-group`, default `spring.application.name`). A task goes to one instance of the group.
- Each claimed task is a lease renewed by heartbeat. If an instance dies, its tasks are retried elsewhere once the lease expires (60 s).
- **Applications & jobs** in the console lists connected groups and instances, their jobs, and the built-in agent (shell and HTTP, inside the server).

## Agent tokens

Super admins manage tokens in **Applications & jobs > Agent tokens** (or with `/api/agent-tokens`).

1. Click **Create a token** and give it a name, for example `billing-app (production)`.
2. Copy the token (it starts with `hulotask_at_`) and set it as `HULOTASK_AGENT_TOKEN` in the application. It is shown **once**: Hulotask only keeps its SHA-256 fingerprint.
3. The list shows when each token was created and last used.

- Give each application its own token, so you can revoke it alone.
- **Disable** refuses a token until it is enabled again; **Revoke** deletes it. Applications using it are disconnected at their next call.
- A lost token cannot be recovered: create a new one and revoke the old one.
- A token is not tied to a namespace: an application holding it may publish jobs in any existing namespace, but a job name cannot be taken over by another worker group.

| Action | Endpoint (super admins) |
| --- | --- |
| List | `GET /api/agent-tokens` |
| Create (the answer holds the secret, once) | `POST /api/agent-tokens` `{"name"}` |
| Rename, enable, disable | `PUT /api/agent-tokens/{id}` `{"name", "enabled"}` |
| Revoke | `DELETE /api/agent-tokens/{id}` |

### Upgrading from `HULOTASK_AGENT_TOKENS`

Earlier versions read the tokens from the `HULOTASK_AGENT_TOKENS` variable. On the first start after the upgrade, migration V7 imports them, hashed, so connected applications keep working; they appear in the list as *imported from configuration*. The variable is then ignored and can be removed. In local development, a new database gets the token `local-development-agent-token` for the example application: delete it outside development.

## Running the example application

`examples/billing-app` is not part of the Docker images. It runs from the source code (JDK 21+, Maven 3.9+) and connects to Hulotask through the console's address:

1. Start Hulotask (`docker compose up -d`), sign in as `admin` and create a token in **Applications & jobs > Agent tokens**.
2. In a clone of the repository, start the application with this token. Its three jobs appear in the palette.

   ```powershell
   $env:HULOTASK_URL = "http://localhost:4200"
   $env:HULOTASK_AGENT_TOKEN = "hulotask_at_…"
   mvn install -DskipTests -pl protocol,hulotask-job-spring-boot-starter -am
   mvn -pl examples/billing-app spring-boot:run
   ```

## Jobs and namespaces

`@HulotaskJob(namespace = "finance", …)` reserves a job to a namespace; without it the job is shared. See [namespaces](namespaces.md#application-jobs).
