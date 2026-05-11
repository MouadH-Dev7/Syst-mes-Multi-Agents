# Plan de Presentation - 10 minutes

## 1. Apercu - 1 minute

- Objectif du SRUU
- Les 8 types d'agents et leurs roles
- Choix d'architecture : DF + ACL + Contract Net + ontologie applicative

## 2. Demonstration - 6 minutes

### Scenario 1 : incidents simultanes

- Lancer la plateforme
- Observer un `FIRE` et un `MEDICAL` emis presque au meme moment
- Montrer `CFP`, `PROPOSE`, `ACCEPT_PROPOSAL`, `REQUEST`, puis l'arrivee des unites
- Signaler que `FAILURE` est reserve aux echecs de coordination specialises, par exemple une saturation hospitaliere

### Scenario 2 : conflit de ressources et reaffectation

- Montrer un second `FIRE` affecte initialement a `firetruck-1`
- Montrer la reevaluation du dispatcher
- Montrer la reaffectation vers `firetruck-2`
- Montrer ensuite l'abandon pompier et la relance d'enchere
- Preciser que l'abandon pompier est notifie au dispatcher par `INFORM` avec evenement `ABORT`

### Scenario 3 : effondrement structurel et audit

- Montrer un `STRUCTURAL_COLLAPSE`
- Montrer la police qui securise le perimetre
- Montrer le camion de secours qui arrive apres autorisation
- Ouvrir `logs/incident-report.txt` et commenter les metriques
- Preciser que la police ne cloture jamais l'incident a la place de l'unite principale

## 3. Bilan critique - 3 minutes

- Reussites : protocole formel, reaffectation dynamique, journalisation
- Difficultes : orchestration asynchrone et coherence des messages
- Evolutions : GUI de grille, ontologie JADE plus formelle, routage medical avance
