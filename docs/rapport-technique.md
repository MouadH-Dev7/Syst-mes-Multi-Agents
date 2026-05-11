# Rapport Technique - SRUU

## 1. Architecture generale

Le systeme est construit autour d'un `DispatcherAgent` central et de sept autres types d'agents specialises.

- `SensorAgent` : point d'entree des incidents. Chaque capteur est fixe sur la grille et emet un `INFORM` contenant un `Incident`.
- `DispatcherAgent` : coeur decisionnel. Il recoit les incidents, consulte le `DF`, lance les encheres `Contract Net`, choisit les gagnants, envoie les `REQUEST` de demarrage, surveille les retours terrain et relance les affectations si necessaire.
- `AmbulanceAgent` : traite les incidents `MEDICAL`.
- `FireTruckAgent` : traite `FIRE` et `STRUCTURAL_COLLAPSE` via les capacites `FIRE` et `RESCUE`.
- `PoliceUnitAgent` : securise le perimetre des incendies et effondrements et patrouille lorsqu'il est inactif.
- `MedicalCoordinatorAgent` : selectionne l'hopital disponible le plus proche et alerte le dispatcher si tout le reseau est sature. En cas de saturation, il retourne aussi un `FAILURE` a l'ambulance concernee.
- `TrafficControllerAgent` : ouvre un corridor d'urgence temporaire pour accelerer le deplacement.
- `IncidentLoggerAgent` : agent passif charge de la trace et du reporting final.

L'etat global n'est jamais partage par variables globales Java. Les positions des unites et les etats de mission sont connus du dispatcher uniquement via ACL.

## 2. Grille urbaine et localisation

La ville est modelisee par des coordonnees `Position(x, y)`.

- Les capteurs ont des positions fixes.
- Les unites de terrain possedent une position dynamique mise a jour par `TickerBehaviour`.
- Le dispatcher ne lit jamais directement la position d'une unite dans une variable partagee : il l'obtient dans `DispatchProposal` et `UnitEvent`.
- Sa vue locale des positions est donc une projection issue des messages ACL recus, jamais d'un acces direct a l'etat interne d'une autre unite.

Le deplacement est incremental via `stepTowards()` a chaque tick, ce qui respecte l'exigence de mouvement progressif.

## 3. Protocoles ACL et ontologie

Le projet emploie les performatives demandees dans des cas operationnels explicites :

- `INFORM`
- `REQUEST`
- `CFP`
- `PROPOSE`
- `ACCEPT_PROPOSAL`
- `REJECT_PROPOSAL`
- `FAILURE` : saturation hospitaliere ou echec de coordination specialisee

Le protocole `FIPA Contract Net` est implemente formellement avec :

- `ContractNetInitiator` dans `DispatcherAgent`
- `ContractNetResponder` dans `InterventionUnitAgent`

Le contenu des messages est formalise avec une ontologie applicative basee sur des objets serialisables :

- `Incident`
- `DispatchProposal`
- `DispatchOrder`
- `UnitEvent`
- `RouteRequest`
- `RouteDirective`
- `HospitalRequest`
- `HospitalAssignment`
- `CoordinationAlert`

Cette structure remplace les chaines ad hoc et rend les echanges plus fiables et plus lisibles.
Elle constitue une ontologie de domaine applicative partagee. Elle n'est pas une ontologie JADE formelle basee sur `Concept` / `Predicate`, ce qui reste une evolution possible.

## 4. Fonction d'utilite du dispatcher

Pour une proposition `p` relative a un incident `i`, le score principal est :

`U(i, p) = 0.35*T + 0.20*E + 0.15*S + 0.15*A + 0.15*C - 0.10*D - 0.10*W`

Avec :

- `T` : adequation metier entre l'incident et la capacite de l'unite
- `E = 1 / (1 + eta)` : score de temps d'arrivee estime
- `S = gravite / 5`
- `A` : disponibilite selon l'etat courant de l'unite
- `C` : confiance locale annoncee par l'unite
- `D = distance / 20`
- `W` : charge de travail courante

Justification :

- Le poids `0.35` sur `T` garantit la priorite metier.
- Le poids `0.20` sur `E` privilegie la rapidite d'intervention.
- La gravite influence fortement la priorite strategique.
- La disponibilite et la confiance locale permettent de departager des unites comparables.
- La distance et la charge de travail penalissent les choix moins efficaces.

Pour les missions de perimetre, une variante plus simple privilegie surtout ETA, disponibilite et distance.

## 5. FSM des agents terrain

Les unites suivent une machine a etats explicite :

1. `IDLE`
2. `PATROLLING`
3. `RESERVED`
4. `EN_ROUTE`
5. `WAITING_ACCESS`
6. `ON_SITE`
7. `ACTIVE`
8. `RETURNING`

Transitions principales :

- `CFP -> PROPOSE`
- `ACCEPT_PROPOSAL -> RESERVED`
- `REQUEST START_MISSION -> EN_ROUTE`
- `ARRIVAL -> ON_SITE -> ACTIVE`
- `RESOLUTION -> RETURNING -> IDLE`
- `STRUCTURAL_COLLAPSE + pas de perimetre -> WAITING_ACCESS`
- `ABORT -> RETURNING`

La police emet un `PERIMETER_SECURED` a l'arrivee, ce qui debloque les autres unites sur un effondrement.
Elle ne cloture jamais elle-meme un incident : elle reste en soutien jusqu'a reception d'un `CANCEL_MISSION` du dispatcher.

## 6. Coordination specialisee

### 6.1 Police et acces securise

Pour `FIRE` et `STRUCTURAL_COLLAPSE`, le dispatcher lance en parallele :

- une affectation principale
- une affectation de perimetre

En cas d'effondrement, l'unite de secours peut entrer dans l'etat `WAITING_ACCESS` tant que la police n'a pas confirme la securisation.

### 6.2 Controle de trafic

Le `TrafficControllerAgent` recoit un `RouteRequest` puis diffuse un `RouteDirective` avec un temps d'expiration. La vitesse effective d'une unite est augmentee uniquement avant ce timeout.

### 6.3 Coordination medicale

Le `MedicalCoordinatorAgent` garde un registre local d'hopitaux avec :

- position
- nombre de lits disponibles

Il choisit l'etablissement disponible le plus proche de l'ambulance. Si aucun lit n'est disponible, il envoie un `FAILURE` a l'ambulance et un `CoordinationAlert` au dispatcher.

## 7. Reaffectation dynamique et robustesse

La robustesse repose sur plusieurs mecanismes :

- aucune attente active
- aucun `Thread.sleep()`
- comportements JADE asynchrones
- encheres multiples sur incidents simultanes
- reevaluation periodique des incidents deja affectes
- reaffectation si une unite meilleure devient disponible
- relance automatique si un camion de pompiers abandonne
- maintien du role de support des unites de police sans cloture artificielle d'incident

Le seuil `REALLOCATION_DELTA` evite des reallocations inutiles pour des gains marginaux.

## 8. Scenario de demonstration integre

Le scenario lance automatiquement :

1. un `FIRE` et un `MEDICAL` simultanes
2. un second `FIRE` qui cree un conflit de ressources
3. une reaffectation visible vers un camion plus optimal
4. un abandon pompier puis une relance automatique
5. un `STRUCTURAL_COLLAPSE` avec securisation de perimetre

## 9. Resultats observes

En execution `nogui`, le logger produit :

- `logs/incident-log.txt`
- `logs/incident-report.txt`

Les metriques calculees incluent :

- nombre total d'evenements
- incidents suivis
- incidents resolus / non resolus
- nombre d'abandons
- temps moyen de reponse jusqu'a l'arrivee
- temps moyen de resolution

## 10. Limites et evolutions

- Une interface graphique de grille dediee pourrait completer la vue JADE standard.
- Une ontologie JADE formelle basee sur `Concept` / `Predicate` pourrait etre ajoutee.
- La politique de saturation hospitaliere peut etre enrichie avec des transferts et des priorites patients.
