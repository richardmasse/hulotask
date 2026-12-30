<p align="right"><a href="README.md">English</a> | <b>Français</b></p>

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/branding/hulotask-logo-dark.svg">
    <img src="docs/branding/hulotask-logo.svg" alt="Hulotask" width="300">
  </picture>
</p>

<p align="center">
  <strong>L’orchestrateur de jobs et de workflows auto-hébergé qui garde un œil sur l’horloge.</strong><br>
  Définir → Exécuter → Surveiller. Concevez vos workflows à la souris ou en YAML, lancez scripts shell, appels HTTP,
  jobs SQL Server Agent, transferts de fichiers et vos propres jobs Spring Boot, et suivez chaque exécution en direct.
</p>

<p align="center">
  <a href="#démarrage-rapide">Démarrage rapide</a> ·
  <a href="#fonctionnalités">Fonctionnalités</a> ·
  <a href="docs/fr/architecture.md">Architecture</a> ·
  <a href="docs/fr/plugins.md">Plugins</a> ·
  <a href="#documentation">Documentation</a> ·
  <a href="https://richardmasse.github.io/hulotask/">Site web</a>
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

## Pourquoi Hulotask ?

La plupart des équipes finissent avec des crons sur un serveur, quelques jobs SQL Server Agent, des scripts qui
déposent des fichiers sur un serveur SFTP et du code batch enfoui dans les applications métier. Hulotask réunit tout cela
dans **une seule console**, avec dépendances, reprises, planifications, droits et logs en direct, sans demander à vos
développeurs d’apprendre un nouveau langage.

- **Aucun YAML obligatoire.** Dessinez le workflow dans le designer graphique ; la vue YAML reste synchronisée pour la revue de code et Git.
- **Votre code devient des tâches.** Ajoutez un starter à une application Spring Boot, annotez une méthode avec `@HulotaskJob` :
  elle apparaît dans la palette du designer avec un formulaire généré depuis ses paramètres.
- **Des agents qui appellent le serveur.** Les applications se connectent à Hulotask en long polling HTTP : aucun port à ouvrir,
  fonctionne derrière un pare-feu, avec autant d’instances que voulu.
- **Un stockage sobre et fiable.** Une base PostgreSQL, des réclamations de tâches en `FOR UPDATE SKIP LOCKED`, des baux et
  des battements de cœur. Plusieurs serveurs Hulotask peuvent la partager.

## Fonctionnalités

| | |
| --- | --- |
| 🎨 **Designer graphique** | Glissez des tâches depuis la palette, reliez-les, remplissez des formulaires générés. Éditeur YAML avec autocomplétion (Ctrl+Espace) et validation en ligne ; les deux vues restent synchronisées. |
| 🧩 **Types de tâches intégrés** | `shell`, `http`, `subflow` (workflows imbriqués, profondeur ≤ 8), plus les types des plugins : **jobs SQL Server Agent** et **transferts de fichiers** entre dossiers et serveurs SFTP. |
| ☕ **Jobs Spring Boot** | `hulotask-job-spring-boot-starter` : méthodes `@HulotaskJob` à paramètres typés (JSON Schema tiré de la signature), logs en direct, barre de progression, annulation coopérative. |
| 🔀 **De vrais DAG** | `dependsOn` avec liens `success` / `failure` / `always`, `startWhen: all \| any`, conditions, boucles `forEach`, `continueOnFailure`, reprises avec délai, timeouts, concurrence par workflow. |
| 🧮 **Expressions** | [JEXL](https://commons.apache.org/proper/commons-jexl/) isolé dans les commandes, URL, corps, paramètres et conditions : dates (`plusDays(today(), -1)`), texte, nombres, `quote()` pour des arguments shell sûrs. Vérifiées à l’enregistrement. |
| ⏰ **Planifications** | Cron (5 ou 6 champs, fuseau IANA), cron Quartz, une fois, périodique (quotidien / hebdomadaire / mensuel avec intervalles et plages horaires), au démarrage. Un catalogue commun avec aperçu des prochaines occurrences. |
| 📈 **Suivi en direct** | Frise des exécutions par workflow (1 h à 1 mois), frise des tâches, logs diffusés en SSE, relance, annulation, backfill, déclencheurs par API. |
| 🔌 **Plugins** | Deux [plugins déjà fournis](#plugins-disponibles) (transfert de fichiers, SQL Server Agent). Déposez un `.jar` dans le dossier des plugins et rechargez, sans redémarrage. Chargeur de classes isolé, mots de passe chiffrés dans les réglages des tâches. |
| 🏢 **Namespaces et droits** | Séparez workflows et exécutions par équipe ou par environnement. Utilisateurs nommés, rôles (Lecteur, Exécutant, Rédacteur, Administrateur de namespace, SuperAdmin) et droits sur un workflow, un namespace entier ou tout, choisis dans une arborescence. |
| 🔐 **Connexion SSO** | OpenID Connect (Microsoft Entra ID, Google, Keycloak, Okta…) avec PKCE ; rôles tirés des rôles d’application ou des groupes. La connexion par mot de passe reste disponible. |
| 🔑 **Jetons d’agent** | Créés, désactivés et révoqués dans la console, un par application ; seule une empreinte SHA-256 est stockée. |
| 🌍 **Console** | Angular 20, en français et en anglais, thème clair, sombre ou système. |
| 🔁 **API d’abord** | Tout ce que fait la console est un point d’API REST (`X-API-Key` pour l’automatisation), plus un protocole d’agent versionné. |

## Démarrage rapide

Prérequis : Docker avec Compose (Docker Desktop en conteneurs Linux sous Windows et macOS).

```bash
# Dans un nouveau dossier nommé hulotask. Dans PowerShell, taper curl.exe au lieu de curl.
curl -fsSLO https://raw.githubusercontent.com/richardmasse/hulotask/main/compose.yaml
curl -fsSL -o .env https://raw.githubusercontent.com/richardmasse/hulotask/main/.env.example
# Modifier .env et remplacer chaque secret d’exemple.
docker compose up -d
```

Ouvrir http://localhost:4200 et se connecter en `admin` avec `HULOTASK_ADMIN_PASSWORD`. Les données PostgreSQL sont conservées dans un volume nommé ; le schéma est géré par Flyway.

Pour changer de version, mettre la nouvelle dans `HULOTASK_VERSION` de `.env`, puis lancer `docker compose up -d`.

Les commandes shell s’exécutent **dans le conteneur backend** (agent intégré). L’image contient `ssh` et `curl` ; monter les clés SSH comme indiqué dans `compose.yaml`. Pour utiliser un autre outil, l’ajouter dans `backend/Dockerfile` et [construire les images](#construire-les-images), ou désactiver l’agent intégré (`HULOTASK_BUILTIN_AGENT=false`) et exécuter le code métier dans vos propres applications via le SDK.

### En local ou derrière un proxy

| Utilisation | Commande |
|---|---|
| En local, http://localhost:4200 | `docker compose up -d` |
| Derrière un reverse proxy, par exemple `https://apps.example.com/hulotask/` | `docker compose -f compose.yaml -f compose.proxy.yaml up -d` |

La seconde demande aussi [`compose.proxy.yaml`](compose.proxy.yaml), un réseau partagé avec le proxy et quelques lignes de configuration Apache ou Nginx : voir [derrière un reverse proxy](docs/fr/reverse-proxy.md).

### Construire les images

Pour lancer vos propres modifications, construire les images depuis le code source :

```bash
git clone https://github.com/richardmasse/hulotask.git && cd hulotask
cp .env.example .env              # PowerShell : Copy-Item .env.example .env
# Modifier .env et remplacer chaque secret d’exemple.
docker compose -f compose.yaml -f compose.build.yaml up --build -d
```

L’application de facturation d’exemple ne fait pas partie des images : voir [lancer l’application d’exemple](docs/fr/agents.md#lancer-lapplication-dexemple).

## Développement local

Prérequis : JDK 21+, Maven 3.9+, Node 22.12+.

```powershell
mvn install -DskipTests                       # une fois, puis après chaque mise à jour : construit protocole, SDK et serveur

# Terminal 1 : orchestrateur (base H2 fichier dans backend/data, port 8082)
mvn -pl backend spring-boot:run

# Terminal 2 : console
cd frontend; npm ci; npm start

# Terminal 3 (facultatif) : application d’exemple qui publie des jobs
mvn -pl examples/billing-app spring-boot:run
```

Ouvrir http://localhost:4200 et se connecter en `admin` / `local-development-key`. Sur une base locale neuve, le jeton d’agent `local-development-agent-token` est créé pour l’application d’exemple ; les jetons se gèrent dans **Applications & jobs > Jetons d’agent**.

## Publier des jobs depuis une application Spring Boot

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
    token: ${HULOTASK_AGENT_TOKEN}          # créé dans la console : Applications & jobs > Jetons d’agent
    worker-group: billing             # par défaut : spring.application.name
    max-concurrency: 4                # jobs exécutés en même temps par cette instance
```

```java
@Component
class BillingJobs {
    @HulotaskJob(id = "billing.close-month", name = "Clôture mensuelle", description = "Génère les factures du mois",
           timeoutSeconds = 1800, retries = 2, concurrency = 1)
    public CloseReport closeMonth(@HulotaskParam("month") YearMonth month,
                                  @HulotaskParam(value = "mode", defaultValue = "SIMULATION") Mode mode,
                                  JobContext ctx) {
        ctx.log("Clôture de {}", month);    // diffusé en direct dans la console
        ctx.progress(50);                   // barre de progression dans la console
        ctx.checkCancelled();               // annulation coopérative
        return new CloseReport(...);        // sortie de la tâche (JSON)
    }
}
```

- Les paramètres sont liés par nom et convertis avec Jackson (`YearMonth`, enums, records, listes, `Optional`…). Leur JSON Schema est tiré de la signature et produit les formulaires de la console.
- L’application ne fait que des connexions **sortantes** (long polling HTTP) : aucun port à ouvrir, fonctionne derrière un pare-feu et avec autant d’instances que voulu.
- Baux et battements de cœur : si une instance tombe, ses tâches sont relancées ailleurs à l’expiration du bail (60 s).
- `id` est ce que les workflows référencent ; `name` est le libellé affiché dans la console ; `namespace` (facultatif, doit exister) réserve le job à un [namespace](docs/fr/namespaces.md#jobs-applicatifs). Avec `name` seul, l’identifiant en est dérivé (`Clôture mensuelle` donne `cloture-mensuelle`).
- Les autres attributs de `@HulotaskJob` sont des valeurs par défaut ; un workflow peut redéfinir `timeoutSeconds`, `retries`, `retryDelaySeconds` par tâche.
- L’indicateur de santé Actuator `hulotaskAgent` donne l’état de la connexion.
- Un exemple complet se trouve dans `examples/billing-app`. Jetons, groupes de workers et baux sont décrits dans [agents](docs/fr/agents.md).

Dans un workflow :

```yaml
- id: close
  type: job
  job: billing.close-month
  params: {month: '${inputs.month}', mode: REAL}   # ${inputs.x}, ${item}, ${execution.id}
```

## Plugins disponibles

Deux plugins sont déjà fournis, prêts à construire et à installer. Leurs sources sont dans [`plugins/`](plugins). Leurs tâches apparaissent dans la palette du designer avec un formulaire généré.

| Plugin | Type de tâche | Ce qu’il fait |
| --- | --- | --- |
| [Transfert de fichiers](plugins/file-transfer-plugin) | `transfert-de-fichiers` | Copie des fichiers entre un dossier et un serveur SFTP, dans tous les sens : filtres sur les noms, sous-dossiers, suppression ou archivage de la source après copie, authentification par mot de passe ou clé privée, vérification de l’empreinte du serveur. |
| [SQL Server Agent](plugins/sqlserver-agent-plugin) | `sqlserver-agent` | Lance un job SQL Server Agent (éventuellement à partir d’une étape), attend son résultat et reprend le message de chaque étape dans les logs de la tâche. Annuler la tâche arrête le job. Les connexions sont déclarées dans un fichier de réglages et peuvent être réservées à certains namespaces. |

```powershell
mvn -pl plugins/file-transfer-plugin,plugins/sqlserver-agent-plugin -am package
New-Item -ItemType Directory -Force installed-plugins
Copy-Item plugins/file-transfer-plugin/target/file-transfer-plugin-0.3.0.jar, plugins/sqlserver-agent-plugin/target/sqlserver-agent-plugin-0.3.0.jar installed-plugins/
```

`installed-plugins/` est le dossier que Docker Compose monte dans le serveur (`backend/plugins/` en développement local). Ouvrir ensuite **Plugins** dans la console et cliquer sur **Recharger** : aucun redémarrage n’est nécessaire. Réglages, exemples et écriture de votre propre plugin : [docs/fr/plugins.md](docs/fr/plugins.md).

## Référence YAML

```yaml
id: month-end
description: Clôture mensuelle
inputs: {month: '2026-11'}          # valeurs par défaut ; HULOTASK_INPUT_MONTH en shell, ${inputs.month} pour les jobs
cron: '0 0 2 1 * *'                 # six champs, UTC (ou associer des planifications nommées avec scheduleIds)
concurrency: 1                      # exécutions simultanées de ce workflow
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
    dependsOn: [extract]                      # s’exécute si extract réussit
  - id: alert
    type: http
    url: https://hooks.example.com/alert
    method: POST
    headers: {Content-Type: application/json}
    body: '{"text":"la clôture a échoué"}'
    dependsOn: [{task: close, when: failure}] # seulement si close échoue
  - id: cleanup
    type: shell
    command: rm -rf work
    dependsOn: [{task: close, when: always}]  # dans tous les cas
```

- `when` : `success` (défaut), `failure`, `always`. Un échec traité par une branche `failure`/`always` qui s’est exécutée, ou toléré avec `continueOnFailure: true`, ne fait pas échouer l’exécution.
- `startWhen` (plusieurs dépendances) : `all` (défaut) attend tous les prédécesseurs et exige que chaque lien soit satisfait ; `any` lance la tâche, une seule fois, dès qu’un lien est satisfait. Ainsi `any` avec des liens `success` signifie « dès que l’un réussit », et `any` avec des liens `always` « dès que l’un se termine, bien ou mal ». Un prédécesseur sauté ne compte pas comme terminé. Les autres prédécesseurs continuent, et un échec non traité parmi eux fait toujours échouer l’exécution.
- `condition: "inputs.env == 'prod' && dayOfWeek(today()) != 'SUNDAY'"` saute la tâche si elle est fausse (voir *Expressions* ci-dessous ; l’ancienne forme `inputs.name == valeur` compare toujours avec le texte `valeur`) ; une tâche sautée saute ses descendants `success`.
- `forEach: [a, b]` exécute la tâche une fois par élément (`${item}`, `HULOTASK_INPUT_ITEM`), séquentiellement ; une reprise rejoue toute la boucle.
- `type: subflow` + `workflow: enfant` exécute un autre workflow (profondeur ≤ 8) et l’attend, sans bloquer de thread.

## Expressions

`${...}` dans une commande, une URL, un en-tête, un corps ou un paramètre de job/plugin, ainsi que la `condition` d’une tâche,
sont des expressions [JEXL](https://commons.apache.org/proper/commons-jexl/) isolées. Elles lisent `inputs.x`, `item` (pas dans
les conditions) et `execution.id`, et n’appellent que les fonctions ci-dessous : aucune classe, méthode, boucle ou affectation Java n’est accessible.

```yaml
command: "export.sh --day ${format(plusDays(today(), -1), 'yyyyMMdd')} --next ${inputs.annee + 1}"
params: {file: "rapport-${format(today(), 'yyyy-MM-dd')}.csv", env: "${upper(inputs.env)}"}
condition: "inputs.env == 'prod' && weekday(today()) <= 5"
```

- Opérateurs : `+ - * / %` (division entière entre entiers : `${inputs.n / 4.0}` pour des décimales), `== != < <= > >=`, `&& || !` (ou `and or not`),
  `a ? b : c`, `a ?? defaut`, `=~ ['a', 'b']` (appartenance à une liste, ou expression régulière). Les textes sont entre guillemets ; une entrée numérique plus un nombre donne une somme.
- Dates (fuseau du serveur) : `today()`, `now()`, `date('2026-12-31')`, `date('31/12/2026', 'dd/MM/yyyy')`, `format(d, 'yyyy-MM-dd HH:mm')`
  (noms en français par défaut, `format(d, 'MMMM', 'en')`), `plusYears/plusMonths/plusWeeks/plusDays/plusHours/plusMinutes/plusSeconds(d, n)`
  et leurs versions `minus…`, `year/month/day/hour/minute/dayOfYear(d)`, `dayOfWeek(d)` (`MONDAY`…), `weekday(d)` (1 = lundi),
  `firstDayOfMonth(d)`, `lastDayOfMonth(d)`, `daysBetween(a, b)`.
- Textes et nombres : `upper`, `lower`, `trim`, `substring(s, debut[, fin])`, `replace(s, a, b)`, `padLeft(s, n[, '0'])`, `number(s)`,
  `size(s)`, `empty(s)`, et `quote(s)`, qui protège une valeur comme un seul argument shell.
- `${HOME}` et les autres `${...}` qui ne lisent aucune variable d’exécution et n’appellent aucune fonction restent tels quels (variables shell).
- Les expressions sont vérifiées à l’enregistrement du workflow (syntaxe, variables, noms de fonctions). Une expression qui échoue
  à l’exécution fait échouer la tâche avec son message (une condition fait échouer la tâche au lieu de la sauter).
- Commandes shell : l’expression est écrite par l’auteur du workflow, mais les *valeurs* des entrées viennent de la personne qui
  lance l’exécution. Utiliser `${quote(inputs.x)}` (fiable avec `sh`, au mieux avec `cmd.exe`) ou `HULOTASK_INPUT_X` pour les valeurs que vous ne maîtrisez pas.

## API

Chaque point d’API accepte une session d’utilisateur nommé ou la clé administrateur `X-API-Key`. Les modifications en session exigent `X-Requested-With: hulotask-console`.

| Action | Point d’API |
| --- | --- |
| Lister / lire / enregistrer des workflows | `GET /api/workflows[?namespace=]`, `GET /api/workflows/{id}`, `POST /api/workflows` `{"yaml", "layout"}` |
| Enregistrer seulement la disposition du designer | `PUT /api/workflows/{id}/layout` |
| Valider (les erreurs portent `taskId`) | `POST /api/workflows/validate` |
| Pause / reprise / suppression | `PATCH /api/workflows/{id}` `{"enabled":false}`, `DELETE /api/workflows/{id}` |
| Lancer / déclencheur / backfill | `POST /api/workflows/{id}/executions`, `POST /api/triggers/{id}`, `POST /api/workflows/{id}/backfill` |
| Exécutions | `GET /api/executions`, `GET /api/executions/timeline`, `GET /api/executions/{id}`, `GET /api/executions/{id}/tasks` |
| Annuler / rejouer | `POST /api/executions/{id}/cancel`, `POST /api/executions/{id}/replay` |
| Événements en direct (SSE) | `GET /api/stream[?execution=id]` |
| Namespaces | `GET /api/namespaces`, `POST /api/namespaces` `{"id","description"}`, `PUT`/`DELETE /api/namespaces/{id}` |
| Types de tâches avec leurs JSON Schemas | `GET /api/task-types` |
| Applications connectées, supprimer un job obsolète | `GET /api/agents`, `DELETE /api/jobs/{key}` |
| Jetons d’agent (SuperAdmin) | `GET`/`POST /api/agent-tokens`, `PUT`/`DELETE /api/agent-tokens/{id}` |
| Planifications | `GET`/`POST /api/schedules`, `DELETE /api/schedules/{id}`, `POST /api/schedules/preview` |
| Utilisateurs (SuperAdmin) | `GET`/`POST /api/users`, `PUT /api/users/{username}` |
| Connexion | `POST /api/auth/login`, `GET /api/auth/me`, `POST /api/auth/logout`, SSO : `GET /api/auth/config`, `/api/auth/sso/login`, `/api/auth/sso/callback` |
| Plugins installés (SuperAdmin) | `GET /api/installed-plugins`, `POST /api/installed-plugins/reload`, `POST /api/installed-plugins`, `DELETE /api/installed-plugins/{file}` |

Protocole d’agent (jeton d’agent en bearer) : `POST /api/agent/v1/{register,poll,heartbeat,deregister}`, `POST /api/agent/v1/tasks/{id}/{logs,complete}`. Les messages sont définis dans le module `protocol`.

## Modules

| Module | Contenu |
| --- | --- |
| `protocol` | Messages agent ↔ serveur versionnés, sans dépendance |
| `backend` | Serveur d’orchestration (API, planificateur, moteur, agent intégré) |
| `hulotask-job-spring-boot-starter` | SDK : `@HulotaskJob`, `JobContext`, agent auto-configuré |
| `plugin-api` | Interface implémentée par les plugins, sans dépendance |
| `plugins/sqlserver-agent-plugin` | Plugin qui lance des jobs SQL Server Agent |
| `plugins/file-transfer-plugin` | Plugin qui copie des fichiers entre dossiers et serveurs SFTP |
| `examples/billing-app` | Application d’exemple qui publie trois jobs |
| `frontend` | Console Angular : designer, exécutions en direct, agents |

## Vérification

```powershell
mvn verify                 # tests du serveur, du SDK et de bout en bout (un vrai agent SDK contre un vrai serveur)
cd frontend; npm ci; npm run build
```

## Limites en production

- Plusieurs instances du serveur peuvent partager une base PostgreSQL : les réclamations de tâches utilisent `FOR UPDATE SKIP LOCKED`, les transitions verrouillent une ligne d’exécution, les occurrences planifiées sont dédupliquées par une clé unique. Les limites de concurrence (`concurrency`, `concurrency` des jobs, `max-active-executions`) sont appliquées par passage de chaque instance et peuvent être brièvement dépassées entre instances.
- La livraison est « au moins une fois » : une tentative dont le worker disparaît est relancée à l’expiration de son bail. Les jobs doivent être idempotents.
- Les tâches shell intégrées partagent l’identité du conteneur backend ; pour du code non fiable, exécuter le travail dans vos propres applications ou dans des conteneurs isolés.
- Les jetons d’agent sont de confiance : leur détenteur peut enregistrer des jobs dans n’importe quel namespace (un nom de job ne peut pas être repris par un autre groupe de workers). Donner à chaque application son propre jeton, pour pouvoir le révoquer seul. `HULOTASK_AGENT_TOKENS` n’est plus lu en fonctionnement : les jetons qu’il contient lors de la mise à jour sont importés une fois par la migration V7 (voir [agents](docs/fr/agents.md)).
- Les logs sont stockés dans PostgreSQL (table en ajout seul, 1 Mo par tentative) ; la rétention et le stockage externe des logs restent à faire.
- Pas encore disponible : références de secrets, piste d’audit, provider Terraform, purge des données.

## Documentation

Chaque page existe en français et en anglais.

- [Architecture](docs/fr/architecture.md) : coordinator, file de tâches, planificateur, reaper, modèle de données, authentification
- [Applications, jobs et jetons d’agent](docs/fr/agents.md)
- [Utilisateurs, noms et designer](docs/fr/users-tasks-designer.md)
- [Connexion SSO (OpenID Connect)](docs/fr/sso.md)
- [Derrière un reverse proxy](docs/fr/reverse-proxy.md)
- [Namespaces](docs/fr/namespaces.md)
- [Planifications, frise et designer](docs/fr/scheduling-timeline-designer.md)
- [Plugins](docs/fr/plugins.md) : transfert de fichiers, SQL Server Agent, écrire le vôtre

## Licence

Hulotask est distribué sous [licence Apache 2.0](LICENSE).
