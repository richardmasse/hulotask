[English](../scheduling-timeline-designer.md) | **Français**

# Planifications, frise et éditeur graphique

La vue **Workflows** présente une frise des exécutions des dernières 24 heures. La liste propose 1 h, 6 h, 12 h, 24 h, 1 jour, 7 jours et 1 mois. « 1 jour » équivaut à 24 heures glissantes ; « 1 mois » conserve le jour du mois précédent, limité au dernier jour de ce mois si nécessaire.

Chaque workflow dispose de sa ligne. Une pastille verte indique une réussite, jaune une exécution en attente ou en cours, rouge un échec ou une interruption, grise une annulation. Les occurrences proches s’empilent pour rester individuellement sélectionnables. Le survol affiche l’état, la date et l’identifiant ; un clic ouvre les détails et les logs. Le filtrage respecte les droits de lecture des exécutions. La frise et la liste de la vue Executions chargent toutes les pages de la période, sans la limite de 100 des activités récentes de l’accueil.

## Créer et associer une planification

Les planifications sont communes à toute l’application, quel que soit le namespace. Seul un SuperAdmin les crée, les modifie, les met en pause ou les supprime, dans le menu **Planifications**. Les autres comptes y voient en lecture seule celles des workflows qu’ils peuvent lire, et leurs cinq prochaines occurrences. Un Rédacteur choisit parmi toutes les planifications existantes dans son workflow.

Modifier une planification change l’horaire de **tous** les workflows qui l’utilisent, dans tous les namespaces.

**Mise à jour depuis une version où les planifications avaient un namespace** : `finance.nightly` devient `nightly`. Si un autre namespace a aussi une planification `nightly`, elle devient `finance-nightly`, avec le nom « Nightly (finance) » ; aucune n’est fusionnée ni perdue, et les workflows suivent. Le journal du serveur liste les changements. Un appel d’API qui envoie encore un `namespace` autre que `default` est refusé.

Les modes disponibles sont :

- **Cron** : cinq champs classiques, ou six avec les secondes en tête ; fuseau horaire IANA, par exemple `Europe/Paris`.
- **Cron Quartz** : syntaxe de Quartz, six champs (secondes, minutes, heures, jour du mois, mois, jour de semaine) et une année facultative, avec `?`, `L`, `W` et `#`. L’un des deux champs de jour doit valoir `?`. Les jours vont de 1 (dimanche) à 7 (samedi), contrairement au mode Cron. Exemple : `0 0 8 ? * 2#1`, le premier lundi du mois à 8 h.
- **Une fois** : date de début et heure, sans nouvelle occurrence après cette date.
- **Périodique** : quotidien, hebdomadaire (intervalle de semaines et jours cochés), mensuel (jour du mois ou rang d’un jour / type de jour, intervalle de mois).
- **Au démarrage** : une exécution par workflow associé au démarrage du serveur, si workflow et planification sont actifs et dans la durée définie.

Les fréquences périodiques offrent une heure fixe ou un intervalle en heures, minutes ou secondes dans une plage quotidienne. Début et fin de plage sont inclus. La durée comprend une date de début et éventuellement une date de fin incluse. Les intervalles hebdomadaires sont ancrés sur le lundi de la semaine de début ; les intervalles mensuels sur le mois de début.

Un jour absent (31 février, cinquième lundi absent) est ignoré. « Jour ouvrable » désigne lundi à vendredi, sans jours fériés. Pour les catégories jour, jour ouvrable et week-end, le rang porte sur les dates correspondantes du mois. Les fréquences répétées ignorent les heures inexistantes au changement d’heure et utilisent la première occurrence d’une heure ambiguë. Une heure fixe inexistante est décalée par les règles du fuseau Java.

Dans l’éditeur d’un workflow, cocher les définitions dans **Planifications du workflow**, puis **Enregistrer**. Plusieurs définitions peuvent être associées. Elles sont conservées dans le YAML :

```yaml
id: daily-report
scheduleIds: [business-morning]
tasks:
  - id: prepare
    type: shell
    command: echo Hello
```

Le champ historique `cron` du workflow reste disponible en UTC ; s’il est combiné à `scheduleIds`, les deux sources déclenchent indépendamment. La pause du workflow suspend toutes ses planifications. Les occurrences manquées déjà enregistrées sont rattrapées une à une après reprise ou redémarrage. Modifier une définition recalcule sa prochaine occurrence à partir du moment où la modification est prise en compte ; ne pas utiliser une modification comme mécanisme de backfill. Les backfills manuels restent réservés au champ `cron` intégré.

Le moteur vérifie les dates environ chaque seconde. Les exécutions peuvent attendre un worker disponible. L’avancement des planifications réutilisables et la création des exécutions correspondantes sont enregistrés dans une même transaction, et chaque occurrence porte une clé unique : plusieurs serveurs partageant la base ne lancent jamais deux fois le même créneau. Une planification associée à un workflow doit en être retirée avant suppression.

## Manipuler le designer

- La palette regroupe les tâches intégrées (Shell, HTTP), les jobs publiés par chaque application connectée (pastille verte = en ligne), les plugins et les sous-workflows. Glisser un élément sur le canevas (un simple clic n’ajoute rien) ; son nom et son identifiant sont rendus uniques automatiquement.
- Tirer la sortie ● d’une tâche jusqu’à une autre tâche pour créer un lien. Cliquer sur un lien pour choisir son mode : **si succès** (défaut), **si échec**, **toujours**, ou le supprimer. Les cycles sont refusés.
- Sélectionner une tâche ouvre ses propriétés : formulaire généré depuis le schéma de son type (commande, URL, paramètres du job…), réglages d’exécution (timeout, retries, condition, boucle) et dépendances. Le bouton ƒx d’un paramètre permet une expression : `${inputs.nom}`, un calcul `${inputs.annee + 1}` ou une fonction de date `${format(plusDays(today(), -1), 'yyyyMMdd')}` (voir *Expressions* dans le README). Le champ condition accepte `==`, `!=`, `&&`, `||` et les mêmes fonctions, avec des suggestions.
- Sans sélection, le panneau édite le workflow : nom, description, entrées par défaut, concurrence.
- Glisser le fond pour déplacer la vue, Ctrl + molette pour zoomer, Maj + glisser pour sélectionner plusieurs tâches. Raccourcis : Suppr, Ctrl+Z / Ctrl+Y, Ctrl+C / Ctrl+V / Ctrl+D, Ctrl+A. **Organiser** applique une disposition automatique en couches.
- La validation serveur s’exécute pendant l’édition ; la tâche en erreur est signalée sur le canevas. Les positions des nœuds sont enregistrées avec le workflow.

## API

`GET /api/executions/timeline?from=<ISO instant>&to=<ISO instant>&page=0&size=500` retourne `{items, hasNext}`. La période maximale est 32 jours, la taille maximale 1 000. Les permissions sont appliquées avant pagination. Les définitions YAML et paramètres d’exécution sont omis de ces réponses ; les détails restent disponibles via l’API d’exécution.

`GET /api/schedules`, `POST /api/schedules`, `DELETE /api/schedules/{id}`, `POST /api/schedules/preview` et `GET /api/schedules/bindings/{workflowId}` exposent le catalogue, les occurrences futures et les curseurs persistants. Les mutations de session conservent la protection `X-Requested-With: hulotask-console`.

## Tests

Tests automatisés : intervalles hebdomadaires et mensuels, rangs mensuels, jours absents, fins de plage et de durée, changement d’heure, cron à cinq et six champs, occurrence unique, démarrage et pause, rejet des références inconnues, pagination au-delà de 100 exécutions et respect des permissions / refus explicites.
