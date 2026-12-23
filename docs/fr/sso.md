[English](../sso.md) | **Français**

# Connexion SSO (OpenID Connect)

Hulotask peut déléguer la connexion à un fournisseur d'identité OpenID Connect : Microsoft Entra ID, Google, Keycloak, Okta, Auth0… La connexion par identifiant et mot de passe reste disponible (compte `admin` de secours, comptes locaux) et la clé API `X-API-Key` ne change pas.

Quand le SSO est activé, l'écran d'accueil et la fenêtre de connexion proposent **Se connecter avec …**. Le navigateur part chez le fournisseur, puis revient sur Hulotask connecté, avec la même session de 8 heures qu'une connexion par mot de passe.

## Configuration

| Variable | Défaut | Rôle |
|---|---|---|
| `HULOTASK_OIDC_ENABLED` | `false` | Active le SSO. |
| `HULOTASK_OIDC_ISSUER` | | URL de l'émetteur (on lui ajoute `/.well-known/openid-configuration`). |
| `HULOTASK_OIDC_CLIENT_ID` | | Identifiant de l'application enregistrée chez le fournisseur. |
| `HULOTASK_OIDC_CLIENT_SECRET` | | Secret de cette application. |
| `HULOTASK_OIDC_REDIRECT_URI` | déduite de la requête | Adresse de retour : `https://<hôte de Hulotask>/api/auth/sso/callback`. À renseigner en production derrière un proxy HTTPS. |
| `HULOTASK_OIDC_SCOPES` | `openid profile email` | Scopes demandés. |
| `HULOTASK_OIDC_LABEL` | `SSO` | Nom affiché sur le bouton (« Se connecter avec Microsoft »). |
| `HULOTASK_OIDC_USERNAME_CLAIM` | `preferred_username` | Claim donnant l'identifiant Hulotask (à défaut : `email`). Il est mis en minuscules. |
| `HULOTASK_OIDC_NAME_CLAIM` | `name` | Claim donnant le nom affiché. |
| `HULOTASK_OIDC_ROLES_CLAIM` | `roles` | Claim contenant les rôles d'application ou les groupes (`groups`…). |
| `HULOTASK_OIDC_SUPER_ADMIN_VALUES` | | Valeurs de ce claim qui donnent le rôle SuperAdmin (séparées par des virgules). |
| `HULOTASK_OIDC_ADMIN_VALUES` | | Valeurs qui donnent le rôle Administrateur sur tous les namespaces (workflows et exécutions, mais pas les utilisateurs, les namespaces ni les planifications). |
| `HULOTASK_OIDC_WRITER_VALUES` | | Valeurs qui donnent le rôle Rédacteur sur tous les workflows. |
| `HULOTASK_OIDC_RUN_VALUES` | | Valeurs qui donnent Lecteur sur les workflows et Exécutant sur les exécutions. |
| `HULOTASK_OIDC_READER_VALUES` | | Valeurs qui donnent le rôle Lecteur. |
| `HULOTASK_OIDC_DEFAULT_ROLE` | `NONE` | Rôle des autres personnes : `READER`, `RUN`, `WRITER`, `ADMIN`, `SUPER_ADMIN` ou `NONE`. `NONE` : seules les personnes ayant déjà un compte Hulotask ou une valeur ci-dessus entrent. |
| `HULOTASK_OIDC_ALLOWED_DOMAINS` | | Domaines d'e-mail autorisés (ex. `acme.com`), utile avec Google. |
| `HULOTASK_OIDC_POST_LOGIN_URL` | `/` | Page de la console ouverte après la connexion. Si Hulotask est publié sous un chemin, ce chemin : `/hulotask/`. |

## Comptes et rôles

- Si un compte Hulotask porte déjà l'identifiant de la personne (par exemple `jane.doe@acme.com`), elle s'y connecte avec ses rôles et portées actuels. Un compte désactivé reste refusé.
- Sinon, un compte est créé à la première connexion si un rôle s'applique (le plus élevé parmi SuperAdmin, Administrateur, Rédacteur, Exécutant, Lecteur, sinon `HULOTASK_OIDC_DEFAULT_ROLE`). Il reçoit ce rôle sur tous les workflows ; un SuperAdmin peut ensuite restreindre ses portées dans **Gestion des utilisateurs**. Son mot de passe est aléatoire et inconnu : seul le SSO l'ouvre, sauf si un SuperAdmin lui en donne un.
- Le rôle n'est appliqué qu'à la création du compte ; les changements de groupes ultérieurs chez le fournisseur ne modifient pas un compte existant.
- **Mise à jour** : `HULOTASK_OIDC_ADMIN_VALUES` et `HULOTASK_OIDC_DEFAULT_ROLE=ADMIN` donnaient SuperAdmin et donnent maintenant Administrateur. Utiliser `HULOTASK_OIDC_SUPER_ADMIN_VALUES` (ou `SUPER_ADMIN`) pour continuer à créer des comptes SuperAdmin. Les comptes existants gardent leur rôle.
- Les identifiants Hulotask acceptent `@`, pour qu'un compte puisse porter une adresse e-mail.

## Exemples

**Microsoft Entra ID** : enregistrer une application (type Web) avec l'URI de redirection `https://hulotask.acme.com/api/auth/sso/callback`, créer un secret client, et éventuellement des rôles d'application `Hulotask.SuperAdmin`, `Hulotask.Admin`, `Hulotask.Writer`, `Hulotask.Run`, `Hulotask.Reader` attribués aux utilisateurs ou groupes.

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

**Google** : `HULOTASK_OIDC_ISSUER=https://accounts.google.com`, `HULOTASK_OIDC_USERNAME_CLAIM=email`, `HULOTASK_OIDC_ALLOWED_DOMAINS=acme.com` (Google ne fournit pas de rôles : créer les comptes à l'avance ou choisir un `HULOTASK_OIDC_DEFAULT_ROLE`).

**Keycloak** : `HULOTASK_OIDC_ISSUER=https://sso.acme.com/realms/<realm>`, avec un mapper qui place les rôles du client dans le claim `roles` (ou `HULOTASK_OIDC_ROLES_CLAIM=groups`).

## Sécurité

Flux « authorization code » avec PKCE (S256), `state` à usage unique lié au navigateur par un cookie `HttpOnly` de 10 minutes, et `nonce`. Le jeton d'identité est reçu directement de l'endpoint token du fournisseur en TLS, authentifié par le secret client ; Hulotask vérifie son émetteur, son audience, son expiration et son nonce (OpenID Connect Core §3.1.3.7). La déconnexion ferme la session Hulotask, pas celle du fournisseur.

Points d'entrée publics : `GET /api/auth/config`, `GET /api/auth/sso/login`, `GET /api/auth/sso/callback`.
