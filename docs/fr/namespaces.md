[English](../namespaces.md) | **Français**

# Namespaces

Un namespace sépare les **workflows** et leurs **exécutions**, par exemple par équipe (`finance`, `ops`) ou par environnement (`dev`, `prod`). Chaque base possède le namespace `default` ; les SuperAdmin en créent d’autres dans **Namespaces** dans la console, ou avec `POST /api/namespaces`.

## Identifiants et références

- Le même identifiant peut exister dans plusieurs namespaces : `finance` et `ops` peuvent avoir chacun un workflow `month-end`.
- Un workflow déclare son namespace dans le YAML ; sans précision, c’est `default` :

  ```yaml
  id: month-end
  namespace: finance
  scheduleIds: [nightly]            # planification commune à tous les namespaces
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
      workflow: shared.notify       # workflow du namespace « shared »
      dependsOn: [close]
  ```

- Les références à un workflow (`workflow`) se résolvent **dans le namespace du workflow**. Écrire `autre.id` pour viser un autre namespace, `default.id` pour le namespace par défaut.
- Les ressources sont enregistrées et adressées par leur **clé** : l’identifiant seul dans `default` (`month-end`), `namespace.id` ailleurs (`finance.month-end`). Les URL utilisent les clés : `GET /api/workflows/finance.month-end`, `POST /api/workflows/finance.month-end/executions`. Les identifiants, exécutions, droits et clients d’API existants ne changent donc pas.
- Les planifications n’ont pas de namespace : `scheduleIds` contient leur identifiant seul, voir [planifications](scheduling-timeline-designer.md#créer-et-associer-une-planification).
- Les listes acceptent `?namespace=` : `/api/workflows`, `/api/executions`, `/api/executions/timeline`. Les exécutions portent un champ `namespace`.

## Droits

Les droits acceptent trois types de portée ; la plus précise l’emporte et `NONE` refuse :

| Portée | Couvre |
| --- | --- |
| `finance.month-end` (ou `month-end` dans default) | Un workflow et ses exécutions |
| `finance.*` | Tous les workflows et exécutions du namespace |
| `*` | Tous les namespaces |

- Le rôle workflow Administrateur se donne sur un namespace (`finance.*`) ou sur tous (`*`), pas sur un seul workflow. Voir [rôles et portées](users-tasks-designer.md#rôles-et-portées).
- Appeler un sous-workflow demande le rôle exécution RUN sur lui.
- `GET /api/namespaces` liste les namespaces où l’utilisateur voit quelque chose.

## Cycle de vie et limites

- Seul un namespace vide (sans workflow) peut être supprimé ; `default` ne peut pas l’être. L’historique des exécutions reste en base et visible des SuperAdmin.
- Déplacer un workflow vers un autre namespace revient à l’enregistrer là-bas (nouvelle clé) et à supprimer l’ancien ; les exécutions passées gardent l’ancienne clé.
- Les droits sur un namespace supprimé restent sur les comptes et s’appliquent de nouveau si un namespace du même nom est recréé.

## Jobs applicatifs

```java
@HulotaskJob(namespace = "finance", id = "close-month", name = "Clôture mensuelle")
```

- Sans `namespace`, un job appartient à `default` et est **partagé** : tous les namespaces peuvent l’utiliser.
- Le namespace doit déjà exister. Sinon l’enregistrement de l’application est refusé (son journal dit pourquoi) et retenté jusqu’à ce qu’un administrateur le crée.
- `job: close-month` se résout d’abord dans le namespace du workflow, puis parmi les jobs partagés. Utiliser la clé complète (`finance.close-month`) depuis un autre namespace ; enregistrer un tel workflow demande le droit de lire `finance`.
- Les utilisateurs ne voient que les jobs partagés et ceux des namespaces qu’ils peuvent lire. Les applications connectées (groupes de workers) restent visibles de tous.
- Le jeton d’agent n’est pas lié à un namespace : une application qui le détient peut publier des jobs dans n’importe quel namespace existant.
- Passer de `@HulotaskJob(name = "finance.close-month")` à `namespace = "finance", id = "close-month"` garde la même clé, donc les workflows continuent de fonctionner. Sinon, ajouter un namespace crée un nouveau job et l’ancien reste dans la liste, marqué **Obsolète**.
- **Applications & jobs** permet aux SuperAdmin et aux administrateurs du namespace du job de supprimer un job qu’aucune instance connectée ne publie plus (`DELETE /api/jobs/{key}`). C’est refusé tant qu’un workflow utilise le job, et la réponse nomme les workflows. L’historique des exécutions est conservé.
- Supprimer un namespace est refusé tant qu’une application connectée y publie des jobs ; les jobs des applications déconnectées sont supprimés avec lui.

## Donner accès à un ou plusieurs namespaces

Dans **Utilisateurs & droits**, la fiche d’un utilisateur propose **Tous les namespaces** ou **Namespaces choisis**. Cocher les namespaces voulus, puis régler pour chacun le rôle sur les workflows et sur les exécutions. Choisir des namespaces retire le droit global `*`.

**Ajouter une portée** ouvre une arborescence : *(Tous les namespaces)*, puis chaque namespace suivi de ses workflows, en retrait. Choisir un namespace pour couvrir tous ses workflows, ou un seul workflow. Un droit sur un workflow précis l’emporte sur celui de son namespace, qui l’emporte sur *Tous les namespaces* ; **Aucun** refuse l’accès. Une portée de namespace doit désigner un namespace existant (un droit déjà détenu sur un namespace supprimé est conservé).
