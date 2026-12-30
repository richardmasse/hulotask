**English** | [Français](fr/plugins.md)

# Plugins

A plugin is a `.jar` file that adds one or more task types to Hulotask. Its tasks appear in the designer's palette with a generated form, and can also be written in YAML. Two plugins are provided, with their sources in [`plugins/`](../plugins): [`plugins/sqlserver-agent-plugin`](../plugins/sqlserver-agent-plugin) starts SQL Server Agent jobs, and [`plugins/file-transfer-plugin`](../plugins/file-transfer-plugin) transfers files between folders and SFTP servers.

## Installing a plugin

1. Copy the `.jar` into the plugins folder.
2. If the plugin has settings, create a `<type>.properties` file next to it.
3. Open **Plugins** in the console (super admins) and click **Reload**. No restart is needed.

| Variable | Default | Purpose |
| --- | --- | --- |
| `HULOTASK_PLUGINS_DIR` | `./plugins` (`/app/plugins` in Docker) | Plugins folder |
| `HULOTASK_PLUGINS_UPLOAD` | `false` | Allows installing and deleting plugins from the console |

With Docker Compose, the `installed-plugins/` folder next to `compose.yaml` is mounted in the container. To install from the console, set `HULOTASK_PLUGINS_UPLOAD=true` in `.env` and make the folder writable by user 10001. Otherwise, you can add `:ro` to this mount in `compose.yaml` to make it read-only.

A plugin runs **inside the server process, with all its rights**: database, environment variables, network. The isolated class loader avoids library conflicts; it does not protect against a malicious plugin. That is why installing from the console is off by default. Install only files you trust.

An unreadable jar, a type already taken or an invalid setting is reported on the **Plugins** page without stopping the server or the other plugins. During a reload, running tasks finish with the former version. With several servers, install the same files on each and reload each.

**`AbstractMethodError` or `NoClassDefFoundError` when loading.** The server uses an older version of the plugin API. With `mvn -pl backend spring-boot:run`, Maven takes the modules installed in the local repository, not the sources. Stop the server and reinstall them before starting it again:

```powershell
mvn install -DskipTests -pl protocol,plugin-api,hulotask-job-spring-boot-starter
```

## Settings and passwords

The `<type>.properties` file accepts `${VARIABLE_NAME}`, replaced by the server's environment variable. A password written this way appears neither in workflows nor in the file. A missing variable is reported as a plugin error. In Docker, declare the variable in the `environment` section of the `backend` service.

### Passwords typed in a task

A plugin can ask for a password in its form. The server encrypts it (AES-256-GCM) before saving the workflow, and afterwards only returns the encrypted value. The key comes from `HULOTASK_SECRET_KEY` (at least 16 characters), required with Docker Compose. If it changes, passwords must be typed again.

- An encrypted value copied into another namespace is refused: type the password again.
- An expression such as `${inputs.password}` is not encrypted, and the inputs of an execution are stored in clear text.
- Anyone who can edit the workflow can reuse the saved password, for example towards another host. Give that right only to people entitled to it.

## File transfer (folder or SFTP)

```powershell
mvn -pl plugins/file-transfer-plugin -am package
New-Item -ItemType Directory -Force installed-plugins
Copy-Item plugins/file-transfer-plugin/target/file-transfer-plugin-0.3.0.jar installed-plugins/
```

The source and the destination are each a folder (`file`) or an `sftp` server: every direction works.

```yaml
name: Send invoices
tasks:
  - name: Send
    type: transfert-de-fichiers
    params:
      source:
        type: file
        path: /data/files/invoices
        pattern: "*.txt"
        recursive: true
        backup: true
      destination:
        type: sftp
        path: /inbox
        host: sftp.example.com
        auth: login
        username: accounting
        password: "typed in the form, encrypted when saved"
        fingerprint: "SHA256:…"
```

| Parameter | Side | Purpose |
| --- | --- | --- |
| `type`, `path` | both | `file` or `sftp`, and folder. An SFTP path without a leading `/` starts from the login folder |
| `pattern` | source | File names, with `*` and `?` (`*.txt;*.csv`). Case-sensitive. All files by default |
| `recursive` | source | Also searches subfolders and reproduces the tree |
| `delete` | source | Deletes each source file once copied |
| `backup`, `backupPath` | `file` source | Moves each copied file into `backup/year/month/day`. Cannot be combined with `delete` |
| `host`, `port` | `sftp` | Server, port 22 by default |
| `auth` | `sftp` | `login` (user name and password) or `certificate` (user name, private key and its optional passphrase) |
| `certificate` | `sftp` | Path of the private key (OpenSSH, PEM or PPK) on the Hulotask machine |
| `fingerprint` | `sftp` | SHA-256 fingerprint of the server |

- A file is written under a temporary name (`.hulotask-part`), then renamed. A file with the same name in the destination is replaced.
- The source is deleted or moved only once the copy is complete. At the first file in error the task fails, and files already processed stay processed.
- When no file is found, the task succeeds and says so in its logs.
- `file` folders are those of the Hulotask machine. With Docker, mount the folder in the `backend` container (example in `compose.yaml`).

**Server identity.** An unknown server is refused, so that the password is never sent to another machine. The error shows the fingerprint received: check it, then paste it in the "Server fingerprint" field. Two optional settings in `transfert-de-fichiers.properties`, in the plugins folder, apply to every task:

```properties
# Known servers, OpenSSH format
known_hosts=/home/hulotask/.ssh/known_hosts
# Accept unknown servers (not recommended outside development)
accept-unknown-hosts=false
```

## Example: SQL Server Agent

```powershell
mvn -pl plugins/sqlserver-agent-plugin -am package
New-Item -ItemType Directory -Force installed-plugins
Copy-Item plugins/sqlserver-agent-plugin/target/sqlserver-agent-plugin-0.3.0.jar installed-plugins/
```

`installed-plugins/sqlserver-agent.properties` (with Docker Compose):

```properties
connection.prod.url=jdbc:sqlserver://sql01:1433;encrypt=true
connection.prod.user=hulotask
connection.prod.password=${SQLAGENT_PROD_PASSWORD}
# Optional: namespaces allowed to use this connection (all by default)
connection.prod.namespaces=finance,ops
```

In a workflow:

```yaml
id: nightly
tasks:
  - id: refresh
    type: sqlserver-agent
    timeoutSeconds: 3600
    params:
      connection: prod
      job: Nightly refresh
```

| Parameter | Purpose |
| --- | --- |
| `connection` | Name of a connection declared in the settings file |
| `job` | Exact job name |
| `step` | Starting step (optional) |
| `pollSeconds` | Polling interval |
| `startOnly` | Succeed as soon as the job has started, without waiting for its result |
| `keepRunningOnCancel` | Do not stop the job when the task is cancelled or times out |

The task takes the job's result, and its logs list every step with its message. By default, cancelling the task or exceeding `timeoutSeconds` also stops the job. SQL Server refuses to start a job that is already running: the task then fails with that message.

### Permissions needed in SQL Server

```sql
USE msdb;
CREATE USER hulotask FOR LOGIN hulotask;
ALTER ROLE SQLAgentOperatorRole ADD MEMBER hulotask;
GRANT SELECT ON dbo.sysjobhistory TO hulotask;
GRANT SELECT ON dbo.sysjobactivity TO hulotask;
```

`SQLAgentOperatorRole` can start and stop every local job. The role alone does not give access to the two history tables, hence the `GRANT`s. The SQL Server Agent service must be running.

## Writing a plugin

Add the dependency `io.github.richardmasse:hulotask-plugin-api` with `provided` scope, implement `io.hulotask.plugin.HulotaskPlugin`, and register the class in `META-INF/services/io.hulotask.plugin.HulotaskPlugin`. The jar must bundle its other libraries: a plugin only sees the JDK and this API.

- `label()` is the displayed name and `description()` the grey text below it. The type is derived from the name ("SQL Server Agent" gives `sql-server-agent`); override `type()` only to keep a type already in use, as the example does.
- `schema()` is a JSON Schema that produces the form. `"x-widget": "password"` masks a field and has it encrypted; `"x-visible-when": {"type": "sftp"}` shows it only when the sibling field has that value; `"x-labels"` gives the labels of an enumeration.
- `configure(settings)` receives the content of the `<type>.properties` file.
- `validate(params)` rejects an incorrect definition when it is saved. A value can be a `${…}` expression, known only at run time.
- `execute(context)` does the work and returns a `PluginResult`. An exception fails the task. Cancellation and timeouts interrupt the thread: let `InterruptedException` propagate after stopping the remote work.

## API

Super admins only: `GET /api/installed-plugins`, `POST /api/installed-plugins/reload`, `POST /api/installed-plugins` (multipart, field `file`) and `DELETE /api/installed-plugins/{file}`.
