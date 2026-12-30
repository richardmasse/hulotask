[English](../plugins.md) | **Français**

# Plugins

Un plugin est un fichier `.jar` qui ajoute un ou plusieurs types de tâches à Hulotask. Ses tâches apparaissent dans la palette du concepteur, avec un formulaire généré, et s’écrivent aussi en YAML. Deux plugins sont fournis, avec leurs sources dans [`plugins/`](../../plugins) : [`plugins/sqlserver-agent-plugin`](../../plugins/sqlserver-agent-plugin) lance des jobs SQL Server Agent, et [`plugins/file-transfer-plugin`](../../plugins/file-transfer-plugin) transfère des fichiers entre dossiers et serveurs SFTP.

## Installer un plugin

1. Copier le `.jar` dans le dossier des plugins.
2. Si le plugin a des réglages, créer à côté un fichier `<type>.properties`.
3. Ouvrir **Plugins** dans la console (SuperAdmin), puis cliquer sur **Recharger**. Aucun redémarrage n’est nécessaire.

| Variable | Défaut | Rôle |
| --- | --- | --- |
| `HULOTASK_PLUGINS_DIR` | `./plugins` (`/app/plugins` dans Docker) | Dossier des plugins |
| `HULOTASK_PLUGINS_UPLOAD` | `false` | Autorise l’installation et la suppression depuis la console |

Avec Docker Compose, le dossier `installed-plugins/` situé à côté de `compose.yaml` est monté dans le conteneur. Pour installer depuis la console, mettre `HULOTASK_PLUGINS_UPLOAD=true` dans `.env` et rendre le dossier accessible en écriture à l’utilisateur 10001. Sinon, ajouter `:ro` à ce montage dans `compose.yaml` permet de le garder en lecture seule.

Un plugin s’exécute **dans le processus du serveur, avec tous ses droits** : base de données, variables d’environnement, réseau. Le chargeur de classes isolé évite les conflits de bibliothèques, il ne protège pas contre un plugin malveillant. C’est pourquoi l’installation depuis la console est désactivée par défaut. N’installer que des fichiers de confiance.

Un jar illisible, un type déjà pris ou un réglage invalide est signalé sur la page **Plugins** sans empêcher le démarrage ni les autres plugins. Lors d’un rechargement, les tâches en cours se terminent avec l’ancienne version. Avec plusieurs serveurs, installer les mêmes fichiers sur chacun et recharger chacun.

**Erreur `AbstractMethodError` ou `NoClassDefFoundError` au chargement.** Le serveur utilise une ancienne version de l’API des plugins. Avec `mvn -pl backend spring-boot:run`, Maven prend les modules installés dans le dépôt local, pas les sources. Arrêter le serveur, puis les réinstaller avant de le relancer :

```powershell
mvn install -DskipTests -pl protocol,plugin-api,hulotask-job-spring-boot-starter
```

## Réglages et mots de passe

Le fichier `<type>.properties` accepte `${NOM_DE_VARIABLE}`, remplacé par la variable d’environnement du serveur. Un mot de passe placé ainsi ne figure ni dans les workflows ni dans le fichier. Une variable absente est signalée comme erreur du plugin. Dans Docker, déclarer la variable dans la section `environment` du service `backend`.

### Mots de passe saisis dans une tâche

Un plugin peut demander un mot de passe dans son formulaire. Le serveur le chiffre (AES-256-GCM) avant d’enregistrer le workflow, et ne renvoie ensuite que la valeur chiffrée. La clé vient de `HULOTASK_SECRET_KEY` (16 caractères au moins), obligatoire avec Docker Compose. Si elle change, il faut ressaisir les mots de passe.

- Une valeur chiffrée copiée dans un autre namespace est refusée : ressaisir le mot de passe.
- Une expression telle que `${inputs.password}` n’est pas chiffrée, et les entrées d’une exécution sont conservées en clair.
- Une personne qui peut modifier le workflow peut réutiliser le mot de passe enregistré, par exemple vers un autre hôte. Réserver ce droit aux personnes habilitées.

## Transfert de fichiers (dossier ou SFTP)

```powershell
mvn -pl plugins/file-transfer-plugin -am package
New-Item -ItemType Directory -Force installed-plugins
Copy-Item plugins/file-transfer-plugin/target/file-transfer-plugin-0.3.0.jar installed-plugins/
```

La source et la destination sont chacune un dossier (`file`) ou un serveur `sftp` : tous les sens sont possibles.

```yaml
name: Envoi des factures
tasks:
  - name: Envoyer
    type: transfert-de-fichiers
    params:
      source:
        type: file
        path: /data/files/factures
        pattern: "*.txt"
        recursive: true
        backup: true
      destination:
        type: sftp
        path: /depot
        host: sftp.example.com
        auth: login
        username: compta
        password: "à saisir, chiffré à l'enregistrement"
        fingerprint: "SHA256:…"
```

| Paramètre | Côté | Rôle |
| --- | --- | --- |
| `type`, `path` | les deux | `file` ou `sftp`, et dossier. Un chemin SFTP sans `/` initial part du dossier de connexion |
| `pattern` | source | Noms de fichiers, avec `*` et `?` (`*.txt;*.csv`). Respecte les majuscules. Tous les fichiers par défaut |
| `recursive` | source | Cherche aussi dans les sous-répertoires et reproduit l’arborescence |
| `delete` | source | Supprime chaque fichier source une fois copié |
| `backup`, `backupPath` | source `file` | Déplace chaque fichier copié dans `backup/année/mois/jour`. Ne se combine pas avec `delete` |
| `host`, `port` | `sftp` | Serveur, port 22 par défaut |
| `auth` | `sftp` | `login` (login et mot de passe) ou `certificate` (login, clé privée et son mot de passe éventuel) |
| `certificate` | `sftp` | Chemin de la clé privée (OpenSSH, PEM ou PPK) sur la machine de Hulotask |
| `fingerprint` | `sftp` | Empreinte SHA-256 du serveur |

- Un fichier est écrit sous un nom temporaire (`.hulotask-part`), puis renommé. Un fichier du même nom dans la destination est remplacé.
- La source n’est supprimée ou déplacée que si la copie est complète. Au premier fichier en erreur, la tâche échoue et les fichiers déjà traités le restent.
- Sans fichier trouvé, la tâche réussit et l’indique dans ses journaux.
- Les dossiers `file` sont ceux de la machine de Hulotask. Avec Docker, monter le dossier dans le conteneur `backend` (exemple dans `compose.yaml`).

**Identité du serveur.** Un serveur inconnu est refusé, pour ne pas envoyer le mot de passe à une autre machine. L’erreur affiche l’empreinte reçue : la vérifier, puis la coller dans le champ « Empreinte du serveur ». Deux réglages facultatifs de `transfert-de-fichiers.properties`, dans le dossier des plugins, s’appliquent à toutes les tâches :

```properties
# Serveurs connus, au format OpenSSH
known_hosts=/home/hulotask/.ssh/known_hosts
# Accepter les serveurs inconnus (déconseillé hors développement)
accept-unknown-hosts=false
```

## Exemple : SQL Server Agent

```powershell
mvn -pl plugins/sqlserver-agent-plugin -am package
New-Item -ItemType Directory -Force installed-plugins
Copy-Item plugins/sqlserver-agent-plugin/target/sqlserver-agent-plugin-0.3.0.jar installed-plugins/
```

`installed-plugins/sqlserver-agent.properties` (avec Docker Compose) :

```properties
connection.prod.url=jdbc:sqlserver://sql01:1433;encrypt=true
connection.prod.user=hulotask
connection.prod.password=${SQLAGENT_PROD_PASSWORD}
# Facultatif : namespaces autorisés à utiliser cette connexion (tous par défaut)
connection.prod.namespaces=finance,ops
```

Dans un workflow :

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

| Paramètre | Rôle |
| --- | --- |
| `connection` | Nom d’une connexion déclarée dans le fichier de réglages |
| `job` | Nom exact du job |
| `step` | Étape de départ (facultatif) |
| `pollSeconds` | Intervalle de suivi |
| `startOnly` | Réussir dès que le job est lancé, sans attendre son résultat |
| `keepRunningOnCancel` | Ne pas arrêter le job quand la tâche est annulée ou dépasse son délai |

La tâche prend le résultat du job, et ses journaux reprennent chaque étape avec son message. Par défaut, annuler la tâche ou dépasser `timeoutSeconds` arrête aussi le job. SQL Server refuse de lancer un job déjà en cours : la tâche échoue alors avec ce message.

### Droits nécessaires dans SQL Server

```sql
USE msdb;
CREATE USER hulotask FOR LOGIN hulotask;
ALTER ROLE SQLAgentOperatorRole ADD MEMBER hulotask;
GRANT SELECT ON dbo.sysjobhistory TO hulotask;
GRANT SELECT ON dbo.sysjobactivity TO hulotask;
```

`SQLAgentOperatorRole` permet de lancer et d’arrêter tous les jobs locaux. Le rôle seul ne donne pas accès aux deux tables de suivi, d’où les `GRANT`. Le service SQL Server Agent doit être démarré.

## Écrire un plugin

Ajouter la dépendance `io.github.richardmasse:hulotask-plugin-api` avec la portée `provided`, implémenter `io.hulotask.plugin.HulotaskPlugin`, puis inscrire la classe dans `META-INF/services/io.hulotask.plugin.HulotaskPlugin`. Le jar doit embarquer ses autres bibliothèques : un plugin ne voit que le JDK et cette API.

- `label()` est le nom affiché et `description()` le texte gris sous ce nom. Le type découle du nom (« SQL Server Agent » donne `sql-server-agent`) ; redéfinir `type()` seulement pour conserver un type déjà utilisé, comme le fait l’exemple.
- `schema()` est un schéma JSON qui produit le formulaire. `"x-widget": "password"` masque un champ et le fait chiffrer ; `"x-visible-when": {"type": "sftp"}` ne l’affiche que si le champ voisin a cette valeur ; `"x-labels"` donne les libellés d’une énumération.
- `configure(settings)` reçoit le contenu du fichier `<type>.properties`.
- `validate(params)` refuse une définition incorrecte à l’enregistrement. Une valeur peut être une expression `${…}`, connue seulement à l’exécution.
- `execute(context)` fait le travail et rend un `PluginResult`. Une exception fait échouer la tâche. L’annulation et le délai interrompent le thread : laisser remonter `InterruptedException` après avoir arrêté le travail distant.

## API

Réservée aux SuperAdmin : `GET /api/installed-plugins`, `POST /api/installed-plugins/reload`, `POST /api/installed-plugins` (multipart, champ `file`) et `DELETE /api/installed-plugins/{file}`.
