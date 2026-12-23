[English](../users-tasks-designer.md) | **Français**

# Utilisateurs, noms et conception des workflows

## Comptes et sessions

Sur une base neuve, un compte `admin` est créé. Son mot de passe initial vient de `HULOTASK_ADMIN_PASSWORD` ; en développement local, il vaut `local-development-key`. Les comptes existants ne sont pas réinitialisés quand la variable change. Avec Compose, définir un mot de passe admin distinct dans `.env`. La clé machine `X-API-Key` reste un accès SuperAdmin complet, pour l’automatisation et le dépannage.

Se connecter, puis ouvrir **Utilisateurs & droits** pour créer des utilisateurs, changer des mots de passe, désactiver des comptes et modifier les droits. Les mots de passe sont hachés en PBKDF2 (Spring Security). Les sessions utilisent des cookies aléatoires HttpOnly, SameSite=Strict, valables huit heures ; seul le hachage des jetons est stocké. Les cookies sont marqués Secure en HTTPS : déployer derrière HTTPS avant un usage à distance. Les écritures en session exigent `X-Requested-With: hulotask-console`, ajouté par la console. Modifier un compte révoque aussitôt ses sessions. Le dernier SuperAdmin actif ne peut être ni désactivé ni rétrogradé. Les identifiants contiennent lettres, chiffres, points, tirets bas, tirets et `@`, pour qu’un compte puisse porter une adresse e-mail.

La connexion peut aussi être déléguée à un fournisseur OpenID Connect (Microsoft Entra ID, Google, Keycloak…) : voir [connexion SSO](sso.md).

## Rôles et portées

Un droit porte sur une **portée** (un workflow, un namespace ou tout) et y donne deux rôles.

| Rôle workflow | Permet |
| --- | --- |
| Aucun (`NONE`) | Rien : le workflow est invisible |
| Lecteur (`READER`) | Voir la définition (YAML et designer), la valider, voir ses planifications |
| Rédacteur (`WRITER`) | En plus : modifier et lancer les workflows existants, y associer des planifications existantes. Comprend le rôle Exécutant sur la même portée |
| Administrateur (`ADMIN`) | En plus : créer, activer, désactiver et supprimer les workflows. Se donne sur un namespace entier (`finance.*`) ou sur tous (`*`) |

| Rôle exécution | Permet |
| --- | --- |
| Aucun (`NONE`) | Rien : exécutions et logs sont invisibles |
| Lecteur (`READER`) | Voir les exécutions, la frise, les logs et le suivi en direct |
| Exécutant (`RUN`) | En plus : lancer, rattraper une période (backfill), annuler, rejouer |

Un compte **SuperAdmin** (`SUPER_ADMIN`) peut tout faire, partout, sans aucun droit à régler. Lui seul gère les utilisateurs, les namespaces, les planifications, les plugins et les jetons d’agent.

La portée d’un droit est un workflow (`finance.month-end`), un namespace entier (`finance.*`) ou tout (`*`) ; la console la choisit dans une arborescence, voir [namespaces](namespaces.md#donner-accès-à-un-ou-plusieurs-namespaces). Le droit le plus précis remplace les deux rôles des droits plus larges ; `NONE` refuse l’accès. Sans droit correspondant, aucun accès.

Dans l’API, `role` vaut `SUPER_ADMIN` ou, pour un utilisateur, `READER`, `RUN` ou `WRITER` : ce rôle ne sert qu’à la création sans `grants`, où il s’applique à `*`. Des `grants` explicitement vides refusent l’accès aux workflows et exécutions.

**Comptes créés avec les anciens rôles** : à la mise à jour, l’administrateur de plateforme devient SuperAdmin, le rôle Exécution sur les workflows devient Lecteur, et Administrateur d’un seul workflow devient Rédacteur. Administrateur d’un namespace ou de tous les namespaces reste Administrateur.

Exemple de corps pour `POST /api/users` :

```json
{
  "username": "operator",
  "displayName": "Opérateur des rapports",
  "password": "un-long-mot-de-passe-de-test",
  "role": "RUN",
  "enabled": true,
  "grants": {
    "report": {"workflowRole": "READER", "executionRole": "RUN"}
  }
}
```

`PUT /api/users/{username}` remplace les informations et les droits du compte. Un mot de passe vide conserve le hachage existant. Les droits d’exécution des sous-workflows sont vérifiés récursivement avant un lancement manuel, un déclenchement, un backfill, un enregistrement de définition ou une relance. Les planifications continuent comme automatisation système après un changement de droits.

## Noms, descriptions et identifiants

Les workflows, les planifications (nom seulement) et les tâches d’un workflow ont un `name` (120 caractères) et une `description` facultative (500). La console ne demande que le nom ; l’identifiant en découle et s’affiche en lecture seule dans les formulaires et listes : minuscules, sans accents, tout autre caractère remplacé par un tiret. « Clôture du mois » donne `cloture-du-mois` ; la console ajoute un numéro si l’identifiant est pris.

- **Workflows et planifications** : l’identifiant est fixé au premier enregistrement. Les renommer ensuite ne change que le nom, donc l’historique, les droits, les planifications et les références restent valides. Dupliquer la définition sous un autre nom pour obtenir un autre identifiant.
- **Tâches d’un workflow** : l’identifiant suit le nom, et les liens des autres tâches sont mis à jour.
- **Définitions existantes** : elles gardent leur identifiant, affiché tant qu’aucun nom n’est donné.
- **YAML** : `id` peut être omis s’il y a un `name` ; le serveur écrit l’identifiant dérivé à l’enregistrement. `dependsOn` et `workflow` continuent de désigner des identifiants.
- **Jobs applicatifs** : `@HulotaskJob(name = "Clôture mensuelle")` sans `id` publie `cloture-mensuelle`.

Dans le designer, chaque bloc affiche le nom, puis la description en gris. Sans description propre, un bloc affiche celle du workflow, du job ou du plugin qu’il exécute. Les tâches s’ajoutent uniquement par glisser-déposer.

## Partager du travail entre workflows

Une tâche se configure dans le workflow qui l’exécute. Pour réutiliser une séquence, en faire un workflow et l’appeler avec une tâche `subflow`. L’ancienne bibliothèque de tâches (`taskRef`) a été retirée : à la mise à jour du serveur, ses tâches sont copiées dans les workflows qui les utilisaient.

## Éditeur et designer graphique

CodeMirror fournit la coloration YAML, les numéros de ligne, l’indentation, l’appariement des crochets, le repli et les marqueurs d’erreur. **Ctrl+Espace** ouvre les suggestions ; **Tab** accepte et **Échap** ferme. Les suggestions couvrent les clés du schéma, les nœuds de dépendance, les types de plugins, les méthodes HTTP et des commandes courantes. Les diagnostics locaux vérifient le YAML, les clés en double et les champs inconnus. **Valider** vérifie sur le serveur la définition typée complète et le graphe de dépendances. Les suggestions de commandes sont des exemples ; les binaires installés et la syntaxe dépendent du worker.

Le **designer** construit les workflows sans YAML : glisser des tâches depuis la palette (types intégrés, jobs applicatifs, plugins, sous-workflows), tracer des liens entre les ports et modifier les propriétés dans des formulaires générés depuis le schéma JSON de chaque type. Les liens se déclenchent en cas de succès, d’échec ou toujours. Annuler/rétablir, copier/coller, sélection multiple, disposition automatique et minicarte sont disponibles ; la validation tourne en direct sur le serveur. Les positions des nœuds sont enregistrées avec le workflow. Voir [planifications, frise et designer](scheduling-timeline-designer.md#manipuler-le-designer) pour les raccourcis.

Changer de mode conserve les entrées, les planifications et les réglages d’exécution. Sans le rôle Rédacteur, une définition est en lecture seule, et le serveur applique aussi les droits.

## API

- `POST /api/auth/login` : identifiant et mot de passe ; pose le cookie de session.
- `GET /api/auth/me`, `POST /api/auth/logout` : identité et déconnexion.
- `GET /api/auth/config`, `GET /api/auth/sso/login`, `GET /api/auth/sso/callback` : connexion SSO OpenID Connect (voir [sso.md](sso.md)).
- `GET /api/users`, `POST /api/users`, `PUT /api/users/{username}` : SuperAdmin.

Références : [complétion CodeMirror](https://codemirror.net/examples/autocompletion/), [stockage des mots de passe Spring Security](https://docs.spring.io/spring-security/reference/features/authentication/password-storage.html).
