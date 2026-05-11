package sruu.agents;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.TickerBehaviour;
import jade.domain.FIPANames;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;
import jade.lang.acl.UnreadableException;
import jade.proto.ContractNetInitiator;
import sruu.model.Capability;
import sruu.model.CoordinationAlert;
import sruu.model.DispatchCommand;
import sruu.model.DispatchOrder;
import sruu.model.DispatchProposal;
import sruu.model.Incident;
import sruu.model.IncidentStatus;
import sruu.model.IncidentType;
import sruu.model.RouteRequest;
import sruu.model.UnitEvent;
import sruu.model.UnitEventType;
import sruu.model.UnitSnapshot;
import sruu.model.UnitStatus;
import sruu.util.AgentUtils;
import sruu.util.Topics;

import java.io.IOException;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Vector;

public class DispatcherAgent extends Agent {
    private static final double REALLOCATION_DELTA = 0.05;

    private final Map<String, Incident> incidents = new HashMap<>();
    private final Map<String, Assignment> primaryAssignments = new HashMap<>();
    private final Map<String, Assignment> perimeterAssignments = new HashMap<>();
    private final Map<String, Assignment> pendingPrimaryAssignments = new HashMap<>();
    private final Map<String, UnitSnapshot> unitSnapshots = new HashMap<>();
    private final Map<String, String> pendingReplacements = new HashMap<>();
    private final Map<String, Set<String>> blockedPrimaryUnits = new HashMap<>();
    private final Set<String> perimeterSecured = new HashSet<>();
    private final Set<String> activeAuctions = new HashSet<>();

    @Override
    // Initialise le repartiteur et demarre ses comportements d'ecoute et de reevaluation.
    protected void setup() {
        AgentUtils.enregistrerService(this, Topics.DISPATCHER_SERVICE, getLocalName());
        addBehaviour(new DispatcherInbox());
        addBehaviour(new TickerBehaviour(this, 4_000L) {
            @Override
            // Reconsidere periodiquement les affectations en cours.
            protected void onTick() {
                reevaluerAffectations();
            }
        });
    }

    private class DispatcherInbox extends CyclicBehaviour {
        @Override
        // Recoit les messages entrants et les dirige vers le bon traitement.
        public void action() {
            ACLMessage message = receive(MessageTemplate.not(
                    MessageTemplate.MatchProtocol(FIPANames.InteractionProtocol.FIPA_CONTRACT_NET)));
            if (message == null) {
                block();
                return;
            }

            Object payload = essayerLireObjetContenu(message);
            if (payload instanceof Incident incident) {
                traiterIncident(incident);
                return;
            }
            if (payload instanceof UnitEvent event) {
                traiterEvenementUnite(event);
                return;
            }
            if (payload instanceof CoordinationAlert alert) {
                journaliserEvenement(alert.category(), alert.referenceId(), alert.message());
            }
        }
    }

    // Enregistre un nouvel incident et lance les enchères necessaires.
    private void traiterIncident(Incident incident) {
        incidents.put(incident.id(), incident);
        incident.definirStatut(IncidentStatus.AUCTIONING);
        journaliserEvenement("DISPATCH", incident.id(), "Nouvel incident recu : " + incident.type());
        lancerEncherePrincipale(incident, false, null);
        if (exigeSupportPerimetre(incident.type())) {
            lancerEncherePerimetre(incident, null);
        }
    }

    // Met a jour l'etat du systeme a partir d'un evenement d'unite.
    private void traiterEvenementUnite(UnitEvent event) {
        unitSnapshots.put(event.snapshot().unitName(), event.snapshot());
        Incident incident = incidents.get(event.incidentId());
        if (incident == null) {
            return;
        }

        switch (event.type()) {
            case READY -> demarrerMission(event.snapshot().unitName(), incident);
            case ARRIVED -> traiterArrivee(event, incident);
            case RESOLVED -> traiterResolution(event, incident);
            case ABORTED -> traiterAbandon(event, incident);
            case PERIMETER_SECURED -> traiterPerimetreSecurise(event, incident);
            case CANCELLED -> journaliserEvenement("REASSIGNMENT", incident.id(),
                    event.snapshot().unitName() + " a annule sa mission precedente");
            case STATUS -> journaliserStatutImportant(event);
        }
    }

    // Traite l'arrivee de l'unite principale sur site.
    private void traiterArrivee(UnitEvent event, Incident incident) {
        if (!estUnitePrincipale(incident.id(), event.snapshot().unitName())) {
            return;
        }
        incident.definirStatut(IncidentStatus.IN_PROGRESS);
        journaliserEvenement("ARRIVAL", incident.id(), event.snapshot().unitName() + " est arrive sur site");
    }

    // Traite la resolution de l'incident par l'unite principale.
    private void traiterResolution(UnitEvent event, Incident incident) {
        if (!estUnitePrincipale(incident.id(), event.snapshot().unitName())) {
            return;
        }
        incident.marquerResolu();
        journaliserEvenement("RESOLVED", incident.id(), "Incident resolu par " + event.snapshot().unitName());
        annulerSupportPerimetre(incident);
        effacerDonneesIncident(incident.id());
    }

    // Gere l'abandon d'une mission et relance les encheres si necessaire.
    private void traiterAbandon(UnitEvent event, Incident incident) {
        journaliserEvenement("ABORT", incident.id(), event.snapshot().unitName() + " a abandonne la mission");
        if (estUnitePrincipale(incident.id(), event.snapshot().unitName())) {
            blockedPrimaryUnits
                    .computeIfAbsent(incident.id(), ignored -> new HashSet<>())
                    .add(event.snapshot().unitName());
            incident.definirStatut(IncidentStatus.ABORTED);
            primaryAssignments.remove(incident.id());
            lancerEncherePrincipale(incident, true, event.snapshot().unitName());
            return;
        }
        if (estUnitePerimetre(incident.id(), event.snapshot().unitName())) {
            perimeterAssignments.remove(incident.id());
            lancerEncherePerimetre(incident, event.snapshot().unitName());
        }
    }

    // Enregistre la securisation du perimetre et debloque l'acces si besoin.
    private void traiterPerimetreSecurise(UnitEvent event, Incident incident) {
        perimeterSecured.add(incident.id());
        journaliserEvenement("PERIMETER", incident.id(),
                event.snapshot().unitName() + " a securise le perimetre");
        Assignment primary = primaryAssignments.get(incident.id());
        if (primary != null) {
            envoyerOrdreDispatch(primary.unitName(), incident, DispatchCommand.ACCESS_GRANTED, false);
        }
    }

    // Journalise seulement les statuts d'unite juges utiles pour le suivi.
    private void journaliserStatutImportant(UnitEvent event) {
        UnitStatus status = event.snapshot().status();
        if (status == UnitStatus.IDLE || status == UnitStatus.PATROLLING || status == UnitStatus.RETURNING) {
            journaliserEvenement("STATUS", event.incidentId(),
                    "%s est %s a %s".formatted(
                            event.snapshot().unitName(),
                            status,
                            event.snapshot().position()));
        }
    }

    // Demarre effectivement la mission d'une unite selectionnee.
    private void demarrerMission(String unitName, Incident incident) {
        if (estUnitePrincipale(incident.id(), unitName)) {
            if (pendingReplacements.containsKey(incident.id())) {
                String oldUnit = pendingReplacements.remove(incident.id());
                envoyerOrdreDispatch(oldUnit, incident, DispatchCommand.CANCEL_MISSION, false);
                journaliserEvenement("REASSIGNMENT", incident.id(),
                        "Mission reaffectee de " + oldUnit + " a " + unitName);
            }

            boolean waitForPerimeter = incident.type() == IncidentType.STRUCTURAL_COLLAPSE
                    && !perimeterSecured.contains(incident.id());
            incident.definirStatut(waitForPerimeter ? IncidentStatus.ACCESS_PENDING : IncidentStatus.DISPATCHED);
            incident.definirUniteAssignee(unitName);

            demanderSupportCirculation(incident, unitName);
            envoyerOrdreDispatch(unitName, incident, DispatchCommand.START_MISSION, waitForPerimeter);
            journaliserEvenement("ASSIGNMENT", incident.id(), "Unite principale engagee : " + unitName);
            return;
        }

        Assignment pending = pendingPrimaryAssignments.get(incident.id());
        if (pending != null && pending.unitName().equals(unitName)) {
            primaryAssignments.put(incident.id(), pendingPrimaryAssignments.remove(incident.id()));
            demarrerMission(unitName, incident);
            return;
        }

        if (estUnitePerimetre(incident.id(), unitName)) {
            demanderSupportCirculation(incident, unitName);
            envoyerOrdreDispatch(unitName, incident, DispatchCommand.START_MISSION, false);
            journaliserEvenement("PERIMETER", incident.id(), "Soutien policier engage : " + unitName);
        }
    }

    // Lance une enchere pour choisir l'unite principale.
    private void lancerEncherePrincipale(Incident incident, boolean reallocation, String excludedUnitName) {
        String lockKey = cleEnchere(incident.id(), "primary");
        if (!activeAuctions.add(lockKey)) {
            return;
        }

        List<AID> candidates = decouvrirCandidatsPrincipaux(incident.id(), incident.type(), excludedUnitName);
        if (candidates.isEmpty()) {
            activeAuctions.remove(lockKey);
            if (!primaryAssignments.containsKey(incident.id())) {
                incident.definirStatut(IncidentStatus.FAILED);
                journaliserEvenement("FAILED", incident.id(), "Aucune unite principale adaptee n'a ete trouvee");
            }
            return;
        }

        ACLMessage cfp = creerMessageObjet(ACLMessage.CFP, incident);
        cfp.setConversationId(conversationEnchere(incident.id(), "primary"));
        cfp.setProtocol(FIPANames.InteractionProtocol.FIPA_CONTRACT_NET);
        candidates.forEach(cfp::addReceiver);

        addBehaviour(new ContractNetInitiator(this, cfp) {
            @Override
            // Traite l'ensemble des reponses recueillies pour l'enchere principale.
            protected void handleAllResponses(Vector responses, Vector acceptances) {
                try {
                    traiterReponsesPrincipales(incident, reallocation, responses, acceptances);
                } finally {
                    activeAuctions.remove(lockKey);
                }
            }

            @Override
            // Libere le verrou d'enchere en cas d'echec protocolaire.
            protected void handleFailure(ACLMessage failure) {
                activeAuctions.remove(lockKey);
            }

            @Override
            // Termine le protocole lorsqu'une unite confirme l'information.
            protected void handleInform(ACLMessage inform) {
                traiterInformContractNet(inform);
            }
        });
    }

    // Selectionne la meilleure proposition pour l'unite principale.
    private void traiterReponsesPrincipales(Incident incident, boolean reallocation, Vector responses, Vector acceptances) {
        List<ProposalEnvelope> proposals = collecterPropositions(responses, acceptances, incident);
        if (proposals.isEmpty()) {
            if (!primaryAssignments.containsKey(incident.id())) {
                incident.definirStatut(IncidentStatus.FAILED);
                journaliserEvenement("FAILED", incident.id(), "L'enchere s'est terminee sans proposition");
            }
            return;
        }

        ProposalEnvelope winner = proposals.stream()
                .filter(proposal -> proposal.proposal.canHandle())
                .max(Comparator.comparingDouble(proposal -> calculerUtilitePrincipale(incident, proposal.proposal)))
                .orElse(null);
        if (winner == null) {
            if (!primaryAssignments.containsKey(incident.id())) {
                incident.definirStatut(IncidentStatus.FAILED);
                journaliserEvenement("FAILED", incident.id(), "Toutes les propositions etaient incompatibles");
            }
            return;
        }

        double winnerUtility = calculerUtilitePrincipale(incident, winner.proposal);
        Assignment current = primaryAssignments.get(incident.id());
        if (reallocation && current != null && winnerUtility <= current.utility() + REALLOCATION_DELTA) {
            journaliserEvenement("REASSIGNMENT", incident.id(),
                    "L'unite actuelle reste meilleure que les alternatives disponibles");
            return;
        }

        if (current != null && !current.unitName().equals(winner.proposal.snapshot().unitName())) {
            pendingReplacements.put(incident.id(), current.unitName());
            pendingPrimaryAssignments.put(incident.id(),
                    new Assignment(winner.proposal.snapshot().unitName(), winnerUtility));
            incident.definirStatut(IncidentStatus.REASSIGNING);
        } else {
            primaryAssignments.put(incident.id(),
                    new Assignment(winner.proposal.snapshot().unitName(), winnerUtility));
        }

        accepterProposition(winner.accept, incident);
        journaliserEvenement(reallocation ? "REASSIGNMENT" : "ASSIGNMENT", incident.id(),
                "Unite principale selectionnee : " + winner.proposal.snapshot().unitName());
    }

    // Lance une enchere pour obtenir une unite de securisation du perimetre.
    private void lancerEncherePerimetre(Incident incident, String excludedUnitName) {
        String lockKey = cleEnchere(incident.id(), "perimeter");
        if (!activeAuctions.add(lockKey)) {
            return;
        }

        List<AID> candidates = decouvrirParService(Capability.PERIMETER.name(), excludedUnitName);
        if (candidates.isEmpty()) {
            activeAuctions.remove(lockKey);
            journaliserEvenement("PERIMETER", incident.id(), "Aucune unite de police disponible");
            return;
        }

        ACLMessage cfp = creerMessageObjet(ACLMessage.CFP, incident);
        cfp.setConversationId(conversationEnchere(incident.id(), "perimeter"));
        cfp.setProtocol(FIPANames.InteractionProtocol.FIPA_CONTRACT_NET);
        candidates.forEach(cfp::addReceiver);

        addBehaviour(new ContractNetInitiator(this, cfp) {
            @Override
            // Traite les reponses recueillies pour l'enchere de perimetre.
            protected void handleAllResponses(Vector responses, Vector acceptances) {
                try {
                    traiterReponsesPerimetre(incident, responses, acceptances);
                } finally {
                    activeAuctions.remove(lockKey);
                }
            }

            @Override
            // Libere le verrou si le protocole echoue pendant l'enchere de perimetre.
            protected void handleFailure(ACLMessage failure) {
                activeAuctions.remove(lockKey);
            }

            @Override
            // Recoit l'information finale d'une unite participante.
            protected void handleInform(ACLMessage inform) {
                traiterInformContractNet(inform);
            }
        });
    }

    // Selectionne la meilleure proposition pour la mission de perimetre.
    private void traiterReponsesPerimetre(Incident incident, Vector responses, Vector acceptances) {
        List<ProposalEnvelope> proposals = collecterPropositions(responses, acceptances, incident);
        if (proposals.isEmpty()) {
            journaliserEvenement("PERIMETER", incident.id(), "Aucune proposition policiere recue");
            return;
        }

        ProposalEnvelope winner = proposals.stream()
                .filter(proposal -> proposal.proposal.canHandle())
                .max(Comparator.comparingDouble(proposal -> calculerUtilitePerimetre(incident, proposal.proposal)))
                .orElse(null);
        if (winner == null) {
            journaliserEvenement("PERIMETER", incident.id(), "Aucune proposition policiere compatible");
            return;
        }

        accepterProposition(winner.accept, incident);
        perimeterAssignments.put(incident.id(),
                new Assignment(winner.proposal.snapshot().unitName(),
                        calculerUtilitePerimetre(incident, winner.proposal)));
        journaliserEvenement("PERIMETER", incident.id(),
                "Unite de police selectionnee : " + winner.proposal.snapshot().unitName());
    }

    // Collecte les propositions valides recues pendant une enchere.
    private List<ProposalEnvelope> collecterPropositions(Vector responses, Vector acceptances, Incident incident) {
        List<ProposalEnvelope> proposals = new ArrayList<>();
        for (Object responseObject : responses) {
            ACLMessage response = (ACLMessage) responseObject;
            ACLMessage reply = response.createReply();
            reply.setPerformative(ACLMessage.REJECT_PROPOSAL);
            acceptances.add(reply);

            if (response.getPerformative() != ACLMessage.PROPOSE) {
                continue;
            }

            DispatchProposal proposal = lireContenu(response, DispatchProposal.class);
            proposals.add(new ProposalEnvelope(proposal, reply));
            journaliserEvenement("PROPOSAL", incident.id(),
                    "%s a propose un delai estime de %.2f min".formatted(
                            proposal.snapshot().unitName(),
                            proposal.etaMinutes()));
        }
        return proposals;
    }

    // Transforme une reponse en acceptation officielle de proposition.
    private void accepterProposition(ACLMessage acceptance, Incident incident) {
        acceptance.setPerformative(ACLMessage.ACCEPT_PROPOSAL);
        try {
            acceptance.setContentObject(incident);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // Recoit la confirmation d'une unite apres un protocole Contract Net.
    private void traiterInformContractNet(ACLMessage inform) {
        Object payload = essayerLireObjetContenu(inform);
        if (!(payload instanceof UnitEvent event) || event.type() != UnitEventType.READY) {
            return;
        }
        unitSnapshots.put(event.snapshot().unitName(), event.snapshot());
        Incident incident = incidents.get(event.incidentId());
        if (incident != null) {
            demarrerMission(event.snapshot().unitName(), incident);
        }
    }

    // Reevalure les affectations afin de detecter une meilleure unite disponible.
    private void reevaluerAffectations() {
        for (Map.Entry<String, Assignment> entry : List.copyOf(primaryAssignments.entrySet())) {
            Incident incident = incidents.get(entry.getKey());
            if (incident == null || incident.status() == IncidentStatus.RESOLVED || incident.status() == IncidentStatus.IN_PROGRESS) {
                continue;
            }
            if (pendingReplacements.containsKey(incident.id())) {
                continue;
            }

            UnitSnapshot snapshot = unitSnapshots.get(entry.getValue().unitName());
            if (snapshot == null) {
                continue;
            }
            if (snapshot.status() == UnitStatus.ON_SITE || snapshot.status() == UnitStatus.ACTIVE) {
                continue;
            }

            lancerEncherePrincipale(incident, true, entry.getValue().unitName());
        }
    }

    // Demande un support de circulation pour une unite engagee.
    private void demanderSupportCirculation(Incident incident, String unitName) {
        List<AID> trafficAgents = AgentUtils.rechercherParService(this, Topics.TRAFFIC_SERVICE);
        if (trafficAgents.isEmpty()) {
            return;
        }

        UnitSnapshot snapshot = unitSnapshots.get(unitName);
        if (snapshot == null) {
            return;
        }

        ACLMessage request = creerMessageObjet(ACLMessage.REQUEST,
                new RouteRequest(incident.id(), unitName, snapshot.position(), incident.position(), 5_000L));
        request.setConversationId(Topics.CONV_ROUTE + incident.id());
        request.addReceiver(trafficAgents.getFirst());
        send(request);
    }

    // Envoie un ordre de mission ou de controle a une unite cible.
    private void envoyerOrdreDispatch(String unitName, Incident incident, DispatchCommand command, boolean waitForPerimeter) {
        ACLMessage request = creerMessageObjet(ACLMessage.REQUEST,
                new DispatchOrder(incident, command, waitForPerimeter));
        request.setConversationId(Topics.CONV_INCIDENT + incident.id());
        request.addReceiver(new AID(unitName, AID.ISLOCALNAME));
        send(request);
    }

    // Indique si un type d'incident exige un support policier de perimetre.
    private boolean exigeSupportPerimetre(IncidentType type) {
        return type == IncidentType.FIRE || type == IncidentType.STRUCTURAL_COLLAPSE;
    }

    // Recherche les unites candidates pour la mission principale.
    private List<AID> decouvrirCandidatsPrincipaux(String incidentId, IncidentType type, String excludedUnitName) {
        String service = switch (type) {
            case MEDICAL -> Capability.MEDICAL.name();
            case FIRE -> Capability.FIRE.name();
            case STRUCTURAL_COLLAPSE -> Capability.RESCUE.name();
        };
        Set<String> blocked = blockedPrimaryUnits.getOrDefault(incidentId, Set.of());
        return decouvrirParService(service, excludedUnitName).stream()
                .filter(aid -> !blocked.contains(aid.getLocalName()))
                .toList();
    }

    // Recherche des agents par service en excluant eventuellement une unite.
    private List<AID> decouvrirParService(String serviceType, String excludedUnitName) {
        List<AID> candidates = AgentUtils.rechercherParService(this, serviceType);
        if (excludedUnitName == null) {
            return candidates;
        }
        return candidates.stream()
                .filter(aid -> !aid.getLocalName().equals(excludedUnitName))
                .toList();
    }

    // Calcule l'utilite d'une proposition pour une mission principale.
    private double calculerUtilitePrincipale(Incident incident, DispatchProposal proposal) {
        UnitSnapshot snapshot = proposal.snapshot();
        double typeMatch = switch (incident.type()) {
            case MEDICAL -> snapshot.capabilities().contains(Capability.MEDICAL) ? 1.0 : 0.0;
            case FIRE -> snapshot.capabilities().contains(Capability.FIRE) ? 1.0 : 0.0;
            case STRUCTURAL_COLLAPSE -> snapshot.capabilities().contains(Capability.RESCUE) ? 1.0 : 0.0;
        };
        double etaScore = 1.0 / (1.0 + proposal.etaMinutes());
        double distanceScore = 1.0 / (1.0 + snapshot.position().calculerDistance(incident.position()));
        double severityScore = incident.severity() / 5.0;
        double availability = calculerScoreDisponibilite(snapshot.status());
        double workloadPenalty = snapshot.workload();

        return (0.30 * typeMatch)
                + (0.25 * etaScore)
                + (0.20 * distanceScore)
                + (0.15 * severityScore)
                + (0.10 * availability)
                + (0.10 * proposal.localConfidence())
                - (0.10 * workloadPenalty);
    }

    // Calcule l'utilite d'une proposition pour une mission de perimetre.
    private double calculerUtilitePerimetre(Incident incident, DispatchProposal proposal) {
        UnitSnapshot snapshot = proposal.snapshot();
        double etaScore = 1.0 / (1.0 + proposal.etaMinutes());
        double distanceScore = 1.0 / (1.0 + snapshot.position().calculerDistance(incident.position()));
        return (0.45 * etaScore)
                + (0.30 * distanceScore)
                + (0.15 * calculerScoreDisponibilite(snapshot.status()))
                + (0.10 * proposal.localConfidence());
    }

    // Convertit un statut d'unite en score de disponibilite.
    private double calculerScoreDisponibilite(UnitStatus status) {
        return switch (status) {
            case IDLE -> 1.0;
            case PATROLLING, RETURNING -> 0.9;
            case RESERVED, EN_ROUTE, WAITING_ACCESS -> 0.5;
            case ON_SITE, ACTIVE, UNAVAILABLE -> 0.1;
        };
    }

    // Verifie si l'unite est l'affectation principale de l'incident.
    private boolean estUnitePrincipale(String incidentId, String unitName) {
        Assignment assignment = primaryAssignments.get(incidentId);
        return assignment != null && assignment.unitName().equals(unitName);
    }

    // Verifie si l'unite est l'affectation de perimetre de l'incident.
    private boolean estUnitePerimetre(String incidentId, String unitName) {
        Assignment assignment = perimeterAssignments.get(incidentId);
        return assignment != null && assignment.unitName().equals(unitName);
    }

    // Annule le support de perimetre lorsqu'il n'est plus necessaire.
    private void annulerSupportPerimetre(Incident incident) {
        Assignment support = perimeterAssignments.get(incident.id());
        if (support != null) {
            envoyerOrdreDispatch(support.unitName(), incident, DispatchCommand.CANCEL_MISSION, false);
        }
    }

    // Nettoie toutes les donnees internes associees a un incident termine.
    private void effacerDonneesIncident(String incidentId) {
        Assignment pending = pendingPrimaryAssignments.remove(incidentId);
        Incident incident = incidents.get(incidentId);
        if (pending != null && incident != null) {
            envoyerOrdreDispatch(pending.unitName(), incident, DispatchCommand.CANCEL_MISSION, false);
        }
        primaryAssignments.remove(incidentId);
        perimeterAssignments.remove(incidentId);
        pendingReplacements.remove(incidentId);
        blockedPrimaryUnits.remove(incidentId);
        perimeterSecured.remove(incidentId);
        activeAuctions.remove(cleEnchere(incidentId, "primary"));
        activeAuctions.remove(cleEnchere(incidentId, "perimeter"));
    }

    // Construit une cle unique de suivi pour une enchere.
    private String cleEnchere(String incidentId, String role) {
        return Topics.CONV_INCIDENT + incidentId + "-" + role;
    }

    // Construit l'identifiant de conversation unique d'une enchere.
    private String conversationEnchere(String incidentId, String role) {
        return cleEnchere(incidentId, role) + "-" + System.nanoTime();
    }

    private record ProposalEnvelope(DispatchProposal proposal, ACLMessage accept) {
    }

    private record Assignment(String unitName, double utility) {
    }

    // Journalise un evenement du repartiteur dans le logger central.
    private void journaliserEvenement(String category, String referenceId, String message) {
        AgentUtils.envoyerJournal(this, category, referenceId, message);
    }

    // Lit et convertit le contenu d'un message ACL.
    private <T> T lireContenu(ACLMessage message, Class<T> type) {
        try {
            return type.cast(message.getContentObject());
        } catch (UnreadableException e) {
            throw new IllegalStateException(e);
        }
    }

    // Essaie de lire l'objet contenu sans interrompre le traitement.
    private Object essayerLireObjetContenu(ACLMessage message) {
        try {
            return message.getContentObject();
        } catch (UnreadableException e) {
            return null;
        }
    }

    // Cree un message ACL standardise pour le projet.
    private ACLMessage creerMessageObjet(int performative, Serializable payload) {
        return AgentUtils.creerMessageObjet(performative, payload);
    }
}
