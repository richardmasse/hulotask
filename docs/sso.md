**English** | [Français](fr/sso.md)

# Single sign-on (OpenID Connect)

Hulotask can delegate sign-in to an OpenID Connect identity provider: Microsoft Entra ID, Google, Keycloak, Okta, Auth0… Sign-in with a user name and password stays available (the emergency `admin` account, local accounts), and the `X-API-Key` does not change.

When SSO is enabled, the home screen and the sign-in dialog offer **Sign in with …**. The browser goes to the provider, then comes back to Hulotask signed in, with the same 8-hour session as a password sign-in.

## Configuration

| Variable | Default | Purpose |
|---|---|---|
| `HULOTASK_OIDC_ENABLED` | `false` | Turns SSO on. |
| `HULOTASK_OIDC_ISSUER` | | Issuer URL (`/.well-known/openid-configuration` is appended to it). |
| `HULOTASK_OIDC_CLIENT_ID` | | Id of the application registered with the provider. |
| `HULOTASK_OIDC_CLIENT_SECRET` | | Secret of that application. |
| `HULOTASK_OIDC_REDIRECT_URI` | derived from the request | Return address: `https://<Hulotask host>/api/auth/sso/callback`. Set it in production behind an HTTPS proxy. |
| `HULOTASK_OIDC_SCOPES` | `openid profile email` | Requested scopes. |
| `HULOTASK_OIDC_LABEL` | `SSO` | Name shown on the button ("Sign in with Microsoft"). |
| `HULOTASK_OIDC_USERNAME_CLAIM` | `preferred_username` | Claim giving the Hulotask user name (falls back to `email`). It is lowercased. |
| `HULOTASK_OIDC_NAME_CLAIM` | `name` | Claim giving the display name. |
| `HULOTASK_OIDC_ROLES_CLAIM` | `roles` | Claim holding app roles or groups (`groups`…). |
| `HULOTASK_OIDC_SUPER_ADMIN_VALUES` | | Values of that claim that give the SuperAdmin role (comma separated). |
| `HULOTASK_OIDC_ADMIN_VALUES` | | Values that give the Administrator role on every namespace (workflows and executions, but not users, namespaces or schedules). |
| `HULOTASK_OIDC_WRITER_VALUES` | | Values that give the Writer role on every workflow. |
| `HULOTASK_OIDC_RUN_VALUES` | | Values that give Reader on workflows and Runner on executions. |
| `HULOTASK_OIDC_READER_VALUES` | | Values that give the Reader role. |
| `HULOTASK_OIDC_DEFAULT_ROLE` | `NONE` | Role of everyone else: `READER`, `RUN`, `WRITER`, `ADMIN`, `SUPER_ADMIN` or `NONE`. `NONE`: only people who already have a Hulotask account or one of the values above get in. |
| `HULOTASK_OIDC_ALLOWED_DOMAINS` | | Allowed e-mail domains (e.g. `acme.com`), useful with Google. |
| `HULOTASK_OIDC_POST_LOGIN_URL` | `/` | Console page opened after sign-in. When Hulotask is published under a path, that path: `/hulotask/`. |

## Accounts and roles

- If a Hulotask account already has the person's user name (for example `jane.doe@acme.com`), they sign in to it with its current roles and scopes. A disabled account is still refused.
- Otherwise an account is created at the first sign-in when a role applies (the highest of SuperAdmin, Administrator, Writer, Runner, Reader, else `HULOTASK_OIDC_DEFAULT_ROLE`). It gets that role on every workflow; a SuperAdmin can then narrow its scopes in **User management**. Its password is random and unknown: only SSO opens it, unless a SuperAdmin gives it one.
- The role is applied only when the account is created; later group changes at the provider do not modify an existing account.
- **Upgrading**: `HULOTASK_OIDC_ADMIN_VALUES` and `HULOTASK_OIDC_DEFAULT_ROLE=ADMIN` used to give SuperAdmin and now give Administrator. Use `HULOTASK_OIDC_SUPER_ADMIN_VALUES` (or `SUPER_ADMIN`) to keep creating SuperAdmin accounts. Existing accounts keep their role.
- Hulotask user names accept `@`, so an account can be an e-mail address.

## Examples

**Microsoft Entra ID**: register an application (Web platform) with the redirect URI `https://hulotask.acme.com/api/auth/sso/callback`, create a client secret and, if you want, the app roles `Hulotask.SuperAdmin`, `Hulotask.Admin`, `Hulotask.Writer`, `Hulotask.Run`, `Hulotask.Reader` assigned to users or groups.

```
HULOTASK_OIDC_ENABLED=true
HULOTASK_OIDC_ISSUER=https://login.microsoftonline.com/<tenant-id>/v2.0
HULOTASK_OIDC_CLIENT_ID=<application-id>
HULOTASK_OIDC_CLIENT_SECRET=<secret>
HULOTASK_OIDC_REDIRECT_URI=https://hulotask.acme.com/api/auth/sso/callback
HULOTASK_OIDC_LABEL=Microsoft
HULOTASK_OIDC_SUPER_ADMIN_VALUES=Hulotask.SuperAdmin
HULOTASK_OIDC_ADMIN_VALUES=Hulotask.Admin
HULOTASK_OIDC_WRITER_VALUES=Hulotask.Writer
HULOTASK_OIDC_RUN_VALUES=Hulotask.Run
HULOTASK_OIDC_READER_VALUES=Hulotask.Reader
```

**Google**: `HULOTASK_OIDC_ISSUER=https://accounts.google.com`, `HULOTASK_OIDC_USERNAME_CLAIM=email`, `HULOTASK_OIDC_ALLOWED_DOMAINS=acme.com` (Google sends no roles: create the accounts beforehand or choose a `HULOTASK_OIDC_DEFAULT_ROLE`).

**Keycloak**: `HULOTASK_OIDC_ISSUER=https://sso.acme.com/realms/<realm>`, with a mapper that puts the client roles in the `roles` claim (or `HULOTASK_OIDC_ROLES_CLAIM=groups`).

## Security

Authorization code flow with PKCE (S256), a single-use `state` bound to the browser by a 10-minute `HttpOnly` cookie, and a `nonce`. The ID token is received directly from the provider's token endpoint over TLS, authenticated by the client secret; Hulotask checks its issuer, audience, expiry and nonce (OpenID Connect Core §3.1.3.7). Signing out closes the Hulotask session, not the provider's.

Public endpoints: `GET /api/auth/config`, `GET /api/auth/sso/login`, `GET /api/auth/sso/callback`.
