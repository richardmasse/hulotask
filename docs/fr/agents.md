[English](../agents.md) | **Français**

# Applications, jobs et jetons d’agent

Les applications métier exécutent leurs propres jobs. Elles ajoutent `hulotask-job-spring-boot-starter`, annotent des méthodes avec `@HulotaskJob` et se connectent à Hulotask avec un **jeton d’agent**. Leurs jobs apparaissent alors dans la palette du designer, avec un formulaire généré depuis leurs paramètres. Le code est décrit dans *Publier des jobs depuis une application Spring Boot* du [README](../../README.fr.md#publier-des-jobs-depuis-une-application-spring-boot).

## Connexion des applications

- L’application ne fait que des appels HTTP **sortants** (long polling) : aucun port à ouvrir, fonctionne derrière un pare-feu et avec autant d’instances que voulu.
- Les instances d’une même application forment un **groupe de workers** (`hulotask.agent.worker-group`, par défaut `spring.application.name`). Une tâche part vers une seule instance du groupe.
- Chaque tâche réclamée est un bail renouvelé par battement de cœur. Si une instance tombe, ses tâches sont relancées ailleurs à l’expiration du bail (60 s).
- **Applications & jobs** dans la console liste les groupes et instances connectés, leurs jobs et l’agent intégré (shell et HTTP, dans le serveur).

## Jetons d’agent

Les SuperAdmin gèrent les jetons dans **Applications & jobs > Jetons d’agent** (ou avec `/api/agent-tokens`).

1. Cliquer sur **Créer un jeton** et lui donner un nom, par exemple `billing-app (production)`.
2. Copier le jeton (il commence par `hulotask_at_`) et le mettre dans `HULOTASK_AGENT_TOKEN` côté application. Il n’est affiché **qu’une fois** : Hulotask ne garde que son empreinte SHA-256.
3. La liste indique la date de création et de dernière utilisation de chaque jeton.

- Donner à chaque application son propre jeton, pour pouvoir le révoquer seul.
- **Désactiver** refuse un jeton jusqu’à sa réactivation ; **Révoquer** le supprime. Les applications qui l’utilisent sont déconnectées à leur prochain appel.
- Un jeton perdu ne se récupère pas : en créer un nouveau et révoquer l’ancien.
- Un jeton n’est pas lié à un namespace : une application qui le détient peut publier des jobs dans n’importe quel namespace existant, mais un nom de job ne peut pas être repris par un autre groupe de workers.

| Action | Point d’API (SuperAdmin) |
| --- | --- |
| Lister | `GET /api/agent-tokens` |
| Créer (la réponse contient le secret, une seule fois) | `POST /api/agent-tokens` `{"name"}` |
| Renommer, activer, désactiver | `PUT /api/agent-tokens/{id}` `{"name", "enabled"}` |
| Révoquer | `DELETE /api/agent-tokens/{id}` |

### Mise à jour depuis `HULOTASK_AGENT_TOKENS`

Les versions précédentes lisaient les jetons dans la variable `HULOTASK_AGENT_TOKENS`. Au premier démarrage après la mise à jour, la migration V7 les importe, hachés, pour que les applications connectées continuent de fonctionner ; ils apparaissent dans la liste comme *importés de la configuration*. La variable est ensuite ignorée et peut être retirée. En développement local, une base neuve reçoit le jeton `local-development-agent-token` pour l’application d’exemple : le supprimer hors développement.

## Lancer l’application d’exemple

`examples/billing-app` ne fait pas partie des images Docker. Elle se lance depuis le code source (JDK 21+, Maven 3.9+) et se connecte à Hulotask par l’adresse de la console :

1. Démarrer Hulotask (`docker compose up -d`), se connecter en `admin` et créer un jeton dans **Applications & jobs > Jetons d’agent**.
2. Dans un clone du dépôt, démarrer l’application avec ce jeton. Ses trois jobs apparaissent dans la palette.

   ```powershell
   $env:HULOTASK_URL = "http://localhost:4200"
   $env:HULOTASK_AGENT_TOKEN = "hulotask_at_…"
   mvn install -DskipTests -pl protocol,hulotask-job-spring-boot-starter -am
   mvn -pl examples/billing-app spring-boot:run
   ```

## Jobs et namespaces

`@HulotaskJob(namespace = "finance", …)` réserve un job à un namespace ; sans cela, le job est partagé. Voir [namespaces](namespaces.md#jobs-applicatifs).
