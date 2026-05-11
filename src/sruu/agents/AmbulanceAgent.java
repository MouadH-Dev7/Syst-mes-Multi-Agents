package sruu.agents;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.TickerBehaviour;
import jade.domain.FIPANames;
import jade.domain.FIPAAgentManagement.FailureException;
import jade.domain.FIPAAgentManagement.NotUnderstoodException;
import jade.domain.FIPAAgentManagement.RefuseException;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;
import jade.lang.acl.UnreadableException;
import jade.proto.ContractNetResponder;
import sruu.model.Capability;
import sruu.model.DispatchOrder;
import sruu.model.DispatchProposal;
import sruu.model.HospitalAssignment;
import sruu.model.HospitalRequest;
import sruu.model.Incident;
import sruu.model.IncidentType;
import sruu.model.Position;
import sruu.model.RouteDirective;
import sruu.model.UnitEvent;
import sruu.model.UnitEventType;
import sruu.model.UnitSnapshot;
import sruu.model.UnitStatus;
import sruu.util.AgentUtils;
import sruu.util.Topics;

import java.io.IOException;
import java.io.Serializable;
import java.util.List;
import java.util.Set;

public class AmbulanceAgent extends Agent {
    private final String language = Topics.LANGUAGE;
    private final String ontology = Topics.ONTOLOGY;

    private Position position;
    private Position basePosition;
    private Position targetPosition;
    private Incident currentIncident;
    private Incident reservedIncident;
    private UnitStatus status = UnitStatus.IDLE;
    private double speed;
    private int workTicksRemaining;
    private long corridorExpiresAt;

    @Override
    // Initialise l'ambulance, ses capacites et ses comportements principaux.
    protected void setup() {
        Object[] args = getArguments();
        basePosition = new Position(Double.parseDouble(args[0].toString()), Double.parseDouble(args[1].toString()));
        position = basePosition;
        speed = Double.parseDouble(args[2].toString());

        AgentUtils.enregistrerServices(this, Set.of(Capability.MEDICAL.name()), getLocalName());

        MessageTemplate contractNetTemplate = MessageTemplate.and(
                MessageTemplate.MatchProtocol(FIPANames.InteractionProtocol.FIPA_CONTRACT_NET),
                MessageTemplate.MatchPerformative(ACLMessage.CFP));

        addBehaviour(new ContractNetResponder(this, contractNetTemplate) {
            @Override
            // Evalue un appel d'offres et propose l'ambulance si elle est disponible.
            protected ACLMessage handleCfp(ACLMessage cfp) throws RefuseException, NotUnderstoodException {
                Incident incident = lireContenu(cfp, Incident.class);
                if (incident == null) {
                    throw new NotUnderstoodException("Missing incident payload");
                }
                if (!peutTraiter(incident)) {
                    throw new RefuseException("unavailable");
                }

                double eta = position.calculerDistance(incident.position()) / Math.max(0.1, calculerVitesseEffective());
                DispatchProposal proposal = new DispatchProposal(
                        incident.id(),
                        creerInstantane(),
                        true,
                        eta,
                        calculerConfianceLocale());

                ACLMessage reply = cfp.createReply();
                reply.setPerformative(ACLMessage.PROPOSE);
                reply.setLanguage(language);
                reply.setOntology(ontology);
                try {
                    reply.setContentObject(proposal);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                return reply;
            }

            @Override
            // Reserve l'ambulance apres l'acceptation de sa proposition.
            protected ACLMessage handleAcceptProposal(ACLMessage cfp, ACLMessage propose, ACLMessage accept)
                    throws FailureException {
                Incident incident = lireContenu(accept, Incident.class);
                reservedIncident = incident;
                status = UnitStatus.RESERVED;

                ACLMessage ready = accept.createReply();
                ready.setPerformative(ACLMessage.INFORM);
                ready.setLanguage(language);
                ready.setOntology(ontology);
                try {
                    ready.setContentObject(new UnitEvent(
                            incident.id(),
                            creerInstantane(),
                            UnitEventType.READY,
                            "Pret a recevoir l'ordre de mission"));
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }

                journaliserEvenement("DISPATCH", incident.id(), getLocalName() + " a accepte la proposition");
                return ready;
            }

            @Override
            // Journalise le rejet d'une proposition emise par l'ambulance.
            protected void handleRejectProposal(ACLMessage cfp, ACLMessage propose, ACLMessage reject) {
                Incident incident = lireContenu(cfp, Incident.class);
                if (incident != null) {
                    journaliserEvenement("DISPATCH", incident.id(), "Proposition rejetee pour " + getLocalName());
                }
            }
        });

        addBehaviour(new CyclicBehaviour() {
            @Override
            // Recoit les ordres du repartiteur et les messages de coordination.
            public void action() {
                MessageTemplate template = MessageTemplate.and(
                        MessageTemplate.not(MessageTemplate.MatchProtocol(FIPANames.InteractionProtocol.FIPA_CONTRACT_NET)),
                        MessageTemplate.or(
                                MessageTemplate.MatchPerformative(ACLMessage.REQUEST),
                                MessageTemplate.or(
                                        MessageTemplate.MatchPerformative(ACLMessage.INFORM),
                                        MessageTemplate.MatchPerformative(ACLMessage.FAILURE))));

                ACLMessage message = receive(template);
                if (message == null) {
                    block();
                    return;
                }

                if (message.getPerformative() == ACLMessage.REQUEST) {
                    Object payload = AgentUtils.lireObjet(message);
                    if (payload instanceof DispatchOrder order) {
                        appliquerOrdreDispatch(order);
                    }
                    return;
                }

                Object payload = essayerLireObjetContenu(message);
                if (payload instanceof RouteDirective routeDirective
                        && routeDirective.unitName().equals(getLocalName())) {
                    corridorExpiresAt = routeDirective.expiresAtEpochMillis();
                    journaliserEvenement("TRAFFIC", routeDirective.incidentId(), "Couloir d'urgence active");
                    return;
                }

                if (payload instanceof HospitalAssignment assignment) {
                    String incidentId = extraireReference(message.getConversationId());
                    if (assignment.saturated()) {
                        journaliserEvenement("MEDICAL", incidentId, "Aucun lit d'hopital disponible");
                    } else {
                        journaliserEvenement("MEDICAL", incidentId,
                                "%s orientee vers %s".formatted(getLocalName(), assignment.hospitalName()));
                    }
                }
            }
        });

        addBehaviour(new TickerBehaviour(this, 1_000L) {
            @Override
            // Met a jour le deplacement et le traitement medical a chaque tick.
            protected void onTick() {
                if (currentIncident == null) {
                    if (status == UnitStatus.RETURNING && targetPosition != null) {
                        position = position.avancerVers(basePosition, speed);
                        if (position.calculerDistance(basePosition) <= 0.01) {
                            position = basePosition;
                            targetPosition = null;
                            status = UnitStatus.IDLE;
                            envoyerEvenementUnite(UnitEventType.STATUS, "Retour a la base");
                        }
                    }
                    return;
                }

                if (status == UnitStatus.EN_ROUTE) {
                    position = position.avancerVers(targetPosition, calculerVitesseEffective());
                    if (position.calculerDistance(targetPosition) <= 0.01) {
                        position = targetPosition;
                        status = UnitStatus.ON_SITE;
                        workTicksRemaining = Math.max(2, 7 - currentIncident.severity());
                        envoyerEvenementUnite(UnitEventType.ARRIVED, "Arrivee sur site");
                    }
                    return;
                }

                if (status == UnitStatus.ON_SITE || status == UnitStatus.ACTIVE) {
                    status = UnitStatus.ACTIVE;
                    workTicksRemaining--;
                    if (workTicksRemaining > 0) {
                        return;
                    }

                    demanderHopital();
                    Incident resolved = currentIncident;
                    currentIncident = null;
                    reservedIncident = null;
                    targetPosition = basePosition;
                    status = UnitStatus.RETURNING;
                    envoyerEvenementUnite(UnitEventType.RESOLVED, "Incident resolu", resolved);
                }
            }
        });
    }

    // Verifie si l'ambulance peut prendre en charge l'incident recu.
    private boolean peutTraiter(Incident incident) {
        return incident.type() == IncidentType.MEDICAL
                && status != UnitStatus.UNAVAILABLE
                && currentIncident == null
                && reservedIncident == null;
    }

    // Calcule la vitesse effective en tenant compte du corridor d'urgence.
    private double calculerVitesseEffective() {
        return System.currentTimeMillis() < corridorExpiresAt ? speed * 1.5 : speed;
    }

    // Estime le niveau de confiance local de l'ambulance.
    private double calculerConfianceLocale() {
        return switch (status) {
            case IDLE -> 1.0;
            case RETURNING -> 0.9;
            case RESERVED, EN_ROUTE, WAITING_ACCESS -> 0.6;
            case ON_SITE, ACTIVE -> 0.3;
            case PATROLLING, UNAVAILABLE -> 0.1;
        };
    }

    // Cree un instantane de l'etat courant de l'ambulance.
    private UnitSnapshot creerInstantane() {
        int workload = (currentIncident == null && reservedIncident == null) ? 0 : 1;
        return new UnitSnapshot(
                getLocalName(),
                "AMBULANCE",
                position,
                status,
                Set.of(Capability.MEDICAL),
                workload,
                0,
                speed);
    }

    // Applique un ordre recu du repartiteur.
    private void appliquerOrdreDispatch(DispatchOrder order) {
        switch (order.command()) {
            case START_MISSION -> {
                if (reservedIncident != null && reservedIncident.id().equals(order.incident().id())) {
                    currentIncident = reservedIncident;
                    reservedIncident = null;
                    targetPosition = currentIncident.position();
                    status = UnitStatus.EN_ROUTE;
                    envoyerEvenementUnite(UnitEventType.STATUS, "Mission demarree");
                }
            }
            case CANCEL_MISSION -> {
                if (correspondIncidentCourantOuReserve(order.incident().id())) {
                    Incident reference = currentIncident != null ? currentIncident : reservedIncident;
                    currentIncident = null;
                    reservedIncident = null;
                    targetPosition = position.calculerDistance(basePosition) <= 0.01 ? null : basePosition;
                    status = targetPosition == null ? UnitStatus.IDLE : UnitStatus.RETURNING;
                    envoyerEvenementUnite(UnitEventType.CANCELLED, "Mission annulee par le repartiteur", reference);
                }
            }
            case ACCESS_GRANTED -> {
            }
        }
    }

    // Verifie si un identifiant correspond a la mission courante ou reservee.
    private boolean correspondIncidentCourantOuReserve(String incidentId) {
        return (currentIncident != null && currentIncident.id().equals(incidentId))
                || (reservedIncident != null && reservedIncident.id().equals(incidentId));
    }

    // Demande un hopital disponible pour l'evacuation du patient.
    private void demanderHopital() {
        if (currentIncident == null) {
            return;
        }
        List<AID> coordinators = AgentUtils.rechercherParService(this, Topics.MEDICAL_COORDINATOR_SERVICE);
        if (coordinators.isEmpty()) {
            return;
        }
        ACLMessage request = creerMessageObjet(ACLMessage.REQUEST,
                new HospitalRequest(currentIncident.id(), getLocalName(), position));
        request.setConversationId(Topics.CONV_HOSPITAL + currentIncident.id());
        request.addReceiver(coordinators.getFirst());
        send(request);
    }

    // Envoie un evenement d'unite base sur la mission active.
    private void envoyerEvenementUnite(UnitEventType type, String detail) {
        Incident reference = currentIncident != null ? currentIncident : reservedIncident;
        envoyerEvenementUnite(type, detail, reference);
    }

    // Envoie un evenement d'unite en y associant un incident de reference.
    private void envoyerEvenementUnite(UnitEventType type, String detail, Incident reference) {
        String incidentId = reference != null ? reference.id() : "UNIT";
        UnitEvent event = new UnitEvent(incidentId, creerInstantane(), type, detail);
        ACLMessage inform = creerMessageObjet(ACLMessage.INFORM, event);
        inform.setConversationId(Topics.CONV_INCIDENT + incidentId);
        List<AID> dispatchers = AgentUtils.rechercherParService(this, Topics.DISPATCHER_SERVICE);
        dispatchers.forEach(inform::addReceiver);
        send(inform);
    }

    // Journalise un evenement lie a l'ambulance.
    private void journaliserEvenement(String category, String referenceId, String message) {
        AgentUtils.envoyerJournal(this, category, referenceId, message);
    }

    // Lit le contenu d'un message ACL et le convertit.
    private <T> T lireContenu(ACLMessage message, Class<T> type) {
        try {
            return type.cast(message.getContentObject());
        } catch (UnreadableException e) {
            throw new IllegalStateException(e);
        }
    }

    // Essaie de lire l'objet contenu sans lever d'erreur bloquante.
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

    // Extrait l'identifiant de reference a partir d'un identifiant de conversation.
    private String extraireReference(String conversationId) {
        if (conversationId == null) {
            return "UNKNOWN";
        }
        int idx = conversationId.indexOf('-');
        return idx >= 0 ? conversationId.substring(idx + 1) : conversationId;
    }
}
