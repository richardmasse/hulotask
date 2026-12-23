[English](../architecture.md) | **Français**

# Architecture

```mermaid
flowchart LR
    UI[Console Angular] -- REST + SSE --> Proxy[Nginx]
    Proxy --> API[API Spring Boot]
    Apps[Applications Spring Boot<br/>starter hulotask-job] -- long poll / heartbeat / logs / complete --> API
    API --> Coordinator
    Scheduler[Planificateur] --> Coordinator
    Dispatcher --> Coordinator
    Coordinator --> DB[(PostgreSQL)]
    Queue[File de tâches<br/>SKIP LOCKED + baux] --> DB
    Builtin[Agent intégré<br/>shell / http] --> Queue
    API --> Queue
    Reaper --> Coordinator
    Coordinator -- après commit --> Events[Bus d'événements] -- SSE --> UI
```

## Plan de contrôle et agents

Le serveur n’attend jamais une tâche. C’est une machine à états sur la base de données :

- **Coordinator** : chaque transition (démarrage, tâche terminée, sous-workflow fini, annulation) s’exécute dans sa propre transaction, qui verrouille exactement une ligne d’exécution. Les transitions d’une exécution sont sérialisées entre threads et entre instances de serveur ; des exécutions différentes avancent en parallèle. Les effets sur d’autres exécutions (démarrer un sous-workflow, prévenir un parent) passent après le commit : deux verrous d’exécution ne sont jamais tenus ensemble, et les interblocages parent/enfant sont impossibles.
- **DAG piloté par événements** : quand une tâche se termine, ses descendants dont toutes les dépendances sont terminées passent aussitôt `READY` (ou `SKIPPED`, en cascade). Une branche lente ne retarde jamais une branche indépendante.
- **File de tâches** : les workers réclament les tâches `READY` de leur groupe avec `SELECT … FOR UPDATE SKIP LOCKED` (index sur `status, worker_group, ready_at`). Une réclamation est un bail renouvelé par battement de cœur. Les reprises sont programmées en plaçant `ready_at` dans le futur ; les itérations `forEach` sont mises en file une par une.
- **Agents** : l’agent intégré (shell, http, groupe `default`) tourne dans le processus du serveur ; les applications utilisent l’agent du SDK et parlent à `/api/agent/v1` avec un jeton d’agent (stocké haché en SHA-256, géré dans la console, voir [agents](agents.md)). Tous partagent la même file, les mêmes baux et battements de cœur ; les workers en attente sont réveillés par des signaux en mémoire, sans interroger la base.
- **Dispatcher** : démarre les exécutions en file dans la limite de `max-active-executions` et de la `concurrency` de chaque workflow, avec une requête de projection et un agrégat par passage. Réveillé à chaque mise en file ou fin.
- **Planificateur** : un tick par seconde ne lit que les lignes échues (`next_fire <= now`, indexé) des crons de workflows et des planifications nommées. Chaque occurrence porte une `occurrence_key` unique : des planificateurs concurrents ne peuvent pas mettre deux fois le même créneau en file.
- **Reaper** : fait échouer les tentatives dont le bail a expiré (worker perdu) ou qui ont dépassé leur délai, règle les sous-workflows et termine les exécutions laissées inachevées par un plantage. Chaque action est une transition idempotente du coordinator.

## Données

- Les définitions sont en YAML. La validation rejette les champs, types, références et paramètres inconnus ainsi que les cycles ; les erreurs nomment la tâche (`taskId`) pour que le designer surligne le nœud.
- Les exécutions figent la définition résolue (références et valeurs par défaut des jobs développées) et les entrées. Ces instantanés sont compilés une fois et mis en cache par SHA-256.
- Les logs sont une table en ajout seul (`task_log`) ; écrire un log ne touche jamais la ligne de la tâche, donc la journalisation n’entre jamais en conflit avec les transitions.
- Flyway gère le schéma (`db/migration/{h2,postgresql}`). V1 met aussi à niveau une base 0.1 sur place (colonnes, migration des logs, exécutions interrompues). V5, écrite en Java, copie les tâches de l’ancienne bibliothèque dans les workflows qui les utilisaient ; la table `task_definition` reste en place, inutilisée. V6 crée la table `agent_token` et V7, en Java, importe les jetons de l’ancien réglage `HULOTASK_AGENT_TOKENS`.

Transitions d’état. Exécution : `QUEUED → RUNNING → SUCCESS | FAILED | CANCELLED` ; tâche : `PENDING → READY → RUNNING → SUCCESS | FAILED | SKIPPED | CANCELLED` (une tentative échouée avec des reprises restantes revient à `READY`).

## Authentification

- Les utilisateurs de la console se connectent par mot de passe (hachage PBKDF2) ou via un fournisseur OpenID Connect ([SSO](sso.md)) ; les deux ouvrent la même session de 8 heures (cookie HttpOnly, dont seul le hachage est stocké).
- L’automatisation utilise la clé administrateur `X-API-Key` ; les applications utilisent des jetons d’agent.
- Les droits portent sur un workflow, un namespace ou tout, et le serveur les vérifie à chaque appel ([utilisateurs](users-tasks-designer.md), [namespaces](namespaces.md)).

## Console

- Mises à jour en direct par Server-Sent Events (`/api/stream`), filtrées selon les droits ; les morceaux de logs ne sont envoyés qu’à ceux qui regardent l’exécution. Une interrogation lente reste en filet de sécurité (et pour les sessions par clé d’API).
- Le designer modifie directement le modèle YAML : palette (types intégrés, jobs applicatifs avec leur état en ligne, plugins, sous-workflows), glisser-déposer, liens tracés de port à port en mode succès/échec/toujours, formulaires de propriétés générés (JSON Schema), annuler/rétablir, copier/coller, sélection multiple, disposition automatique en couches, minicarte, validation serveur en direct. Les positions des nœuds sont enregistrées à part (`workflow.layout`).
- Le même canevas affiche les exécutions en direct : états, reprises, barres de progression, logs par nœud.

## Plugins

`PluginManager` charge chaque jar du dossier des plugins dans son propre chargeur de classes, qui ne voit que le JDK et `plugin-api`. Les types installés rejoignent les types intégrés et tournent sur l’agent intégré, avec les mêmes délais, reprises, annulations et logs. Voir [plugins](plugins.md).

## Packages du serveur

Le code du serveur est dans `io.hulotask.server`, avec un package par domaine ; les tests suivent le même découpage.

| Package | Contenu |
| --- | --- |
| `api` | API REST des workflows et des exécutions, réponses d’erreur |
| `workflow` | Définitions : modèle, validation du YAML, expressions |
| `execution` | Exécutions, tâches exécutées et logs (entités, repositories) |
| `engine` | Façade `Engine`, `Coordinator`, `Dispatcher`, file des tâches, agent intégré, bus d’événements |
| `agent` | Protocole des agents, instances connectées, jetons, jobs publiés |
| `task` | Types de tâches intégrés (`TaskPlugin`, shell, HTTP) et leur catalogue |
| `plugins` | Jars de plugins installés |
| `schedule` | Planifications et leurs liens avec les workflows |
| `namespace` | Namespaces et règles de nommage |
| `security` | Utilisateurs, sessions, droits, SSO, chiffrement des secrets |
| `migration` | Migrations Flyway écrites en Java |
