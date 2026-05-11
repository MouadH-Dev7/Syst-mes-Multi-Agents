# SRUU - Systeme de Reponse aux Urgences Urbaines

Simulation JADE d'un systeme urbain de reponse aux urgences conforme au cahier des charges du projet SMA.

## Agents implementes

Le projet contient exactement les 8 types d'agents demandes :

1. `SensorAgent`
2. `DispatcherAgent`
3. `AmbulanceAgent`
4. `FireTruckAgent`
5. `PoliceUnitAgent`
6. `MedicalCoordinatorAgent`
7. `TrafficControllerAgent`
8. `IncidentLoggerAgent`

## Caracteristiques principales

- Communication exclusivement via messages `FIPA-ACL`
- Recherche des services par `DF`
- Protocole formel `FIPA Contract Net` avec `ContractNetInitiator` et `ContractNetResponder`
- Ontologie applicative basee sur des objets serialisables :
  `Incident`, `DispatchProposal`, `DispatchOrder`, `UnitEvent`,
  `RouteRequest`, `RouteDirective`, `HospitalRequest`, `HospitalAssignment`
- Deplacement incremental des unites via `TickerBehaviour`
- Reaffectation dynamique si une unite plus avantageuse devient disponible
- Gestion d'abandon des pompiers et relance automatique d'enchere
- Journalisation structuree et rapport final dans `logs/`

## Types d'incidents

- `FIRE`
- `MEDICAL`
- `STRUCTURAL_COLLAPSE`

## Structure

- `src/sruu/Main.java` : lancement de la plateforme et scenario de demonstration
- `src/sruu/agents/` : agents JADE
- `src/sruu/model/` : objets de domaine echanges dans les messages ACL
- `docs/rapport-technique.md` : rapport technique
- `docs/presentation-plan.md` : plan de presentation
- `logs/` : journal et rapport generes par le logger

## Compilation

```powershell
New-Item -ItemType Directory -Force out | Out-Null
javac -cp "lib/jade.jar" -d out (Get-ChildItem -Recurse -Filter *.java src | ForEach-Object { $_.FullName })
```

## Execution

```powershell
java -cp "out;lib/jade.jar" sruu.Main
```

Mode sans interface :

```powershell
java -cp "out;lib/jade.jar" sruu.Main nogui
```

## Scenarios de demonstration integres

1. Deux incidents simultanes `FIRE` et `MEDICAL`
2. Conflit de ressources avec reaffectation visible d'un camion de pompiers
3. Incident `STRUCTURAL_COLLAPSE` avec securisation du perimetre par la police
4. Rapport final du logger avec temps moyens, incidents resolus et abandons
