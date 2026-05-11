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

public class FireTruckAgent extends Agent {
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
    private boolean perimeterClearanceGranted = true;
    private int waterReserve = 8;

    @Override
    // Initialise le camion incendie, ses ressources et ses comportements.
    protected void setup() {
        Object[] args = getArguments();
        basePosition = new Position(Double.parseDouble(args[0].toString()), Double.parseDouble(args[1].toString()));
        position = basePosition;
        speed = Double.parseDouble(args[2].toString());

        AgentUtils.enregistrerServices(this,
                Set.of(Capability.FIRE.name(), Capability.RESCUE.name()),
                getLocalName());

        MessageTemplate contractNetTemplate = MessageTemplate.and(
                MessageTemplate.MatchProtocol(FIPANames.InteractionProtocol.FIPA_CONTRACT_NET),
                MessageTemplate.MatchPerformative(ACLMessage.CFP));

        addBehaviour(new ContractNetResponder(this, contractNetTemplate) {
            @Override
            // Evalue un appel d'offres et prepare une proposition si l'unite est disponible.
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
            // Reserve le camion apres acceptation de sa proposition.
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
            // Journalise le refus du repartiteur.
            protected void handleRejectProposal(ACLMessage cfp, ACLMessage propose, ACLMessage reject) {
                Incident incident = lireContenu(cfp, Incident.class);
                if (incident != null) {
                    journaliserEvenement("DISPATCH", incident.id(), "Proposition rejetee pour " + getLocalName());
                }
            }
        });

        addBehaviour(new CyclicBehaviour() {
            @Override
            // Traite les ordres du repartiteur et les consignes de circulation.
            public void action() {
                MessageTemplate template = MessageTemplate.and(
                        MessageTemplate.not(MessageTemplate.MatchProtocol(FIPANames.InteractionProtocol.FIPA_CONTRACT_NET)),
                        MessageTemplate.or(
                                MessageTemplate.MatchPerformative(ACLMessage.REQUEST),
                                MessageTemplate.MatchPerformative(ACLMessage.INFORM)));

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
                }
            }
        });

        addBehaviour(new TickerBehaviour(this, 1_000L) {
            @Override
            // Met a jour la progression de la mission incendie a chaque tick.
            protected void onTick() {
                if (currentIncident == null) {
                    if (status == UnitStatus.RETURNING && targetPosition != null) {
                        position = position.avancerVers(basePosition, speed);
                        if (position.calculerDistance(basePosition) <= 0.01) {
                            position = basePosition;
                            targetPosition = null;
                            status = UnitStatus.IDLE;
                            waterReserve = 8;
                            envoyerEvenementUnite(UnitEventType.STATUS, "Retour a la base");
                        }
                    }
                    return;
                }

                if (status == UnitStatus.EN_ROUTE) {
                    position = position.avancerVers(targetPosition, calculerVitesseEffective());
                    if (currentIncident.type() == IncidentType.STRUCTURAL_COLLAPSE
                            && !perimeterClearanceGranted
                            && position.calculerDistance(targetPosition) <= 1.0) {
                        status = UnitStatus.WAITING_ACCESS;
                        envoyerEvenementUnite(UnitEventType.STATUS, "En attente de l'autorisation de la police");
                        return;
                    }
                    if (position.calculerDistance(targetPosition) <= 0.01) {
                        position = targetPosition;
                        status = UnitStatus.ON_SITE;
                        workTicksRemaining = currentIncident.severity() + 2;
                        envoyerEvenementUnite(UnitEventType.ARRIVED, "Arrivee sur site");
                    }
                    return;
                }

                if (status == UnitStatus.WAITING_ACCESS) {
                    return;
                }

                if (status == UnitStatus.ON_SITE || status == UnitStatus.ACTIVE) {
                    status = UnitStatus.ACTIVE;
                    workTicksRemaining--;
                    waterReserve--;

                    if (currentIncident.type() == IncidentType.FIRE && waterReserve <= 0) {
                        Incident aborted = currentIncident;
                        currentIncident = null;
                        reservedIncident = null;
                        targetPosition = basePosition;
                        perimeterClearanceGranted = true;
                        status = UnitStatus.RETURNING;
                        envoyerEvenementUnite(UnitEventType.ABORTED, "Mission abandonnee", aborted);
                        return;
                    }

                    if (workTicksRemaining > 0) {
                        return;
                    }

                    Incident resolved = currentIncident;
                    currentIncident = null;
                    reservedIncident = null;
                    targetPosition = basePosition;
                    perimeterClearanceGranted = true;
                    status = UnitStatus.RETURNING;
                    envoyerEvenementUnite(UnitEventType.RESOLVED, "Incident resolu", resolved);
                }
            }
        });
    }

    // Verifie si le camion peut prendre en charge l'incident.
    private boolean peutTraiter(Incident incident) {
        return (incident.type() == IncidentType.FIRE || incident.type() == IncidentType.STRUCTURAL_COLLAPSE)
                && status != UnitStatus.UNAVAILABLE
                && currentIncident == null
                && reservedIncident == null;
    }

    // Calcule la vitesse effective selon les conditions de circulation.
    private double calculerVitesseEffective() {
        return System.currentTimeMillis() < corridorExpiresAt ? speed * 1.5 : speed;
    }

    // Estime la confiance locale de l'unite pour l'appel d'offres.
    private double calculerConfianceLocale() {
        return switch (status) {
            case IDLE -> 1.0;
            case RETURNING -> 0.9;
            case RESERVED, EN_ROUTE, WAITING_ACCESS -> 0.6;
            case ON_SITE, ACTIVE -> 0.3;
            case PATROLLING, UNAVAILABLE -> 0.1;
        };
    }

    // Produit un instantane de l'etat courant du camion.
    private UnitSnapshot creerInstantane() {
        int workload = (currentIncident == null && reservedIncident == null) ? 0 : 1;
        return new UnitSnapshot(
                getLocalName(),
                "FIRE_TRUCK",
                position,
                status,
                Set.of(Capability.FIRE, Capability.RESCUE),
                workload,
                0,
                speed);
    }

    // Applique un ordre de mission provenant du repartiteur.
    private void appliquerOrdreDispatch(DispatchOrder order) {
        switch (order.command()) {
            case START_MISSION -> {
                if (reservedIncident != null && reservedIncident.id().equals(order.incident().id())) {
                    currentIncident = reservedIncident;
                    reservedIncident = null;
                    targetPosition = currentIncident.position();
                    perimeterClearanceGranted = !order.waitForPerimeterClearance();
                    status = UnitStatus.EN_ROUTE;
                    envoyerEvenementUnite(UnitEventType.STATUS, "Mission demarree");
                }
            }
            case CANCEL_MISSION -> {
                if (correspondIncidentCourantOuReserve(order.incident().id())) {
                    Incident reference = currentIncident != null ? currentIncident : reservedIncident;
                    currentIncident = null;
                    reservedIncident = null;
                    perimeterClearanceGranted = true;
                    targetPosition = position.calculerDistance(basePosition) <= 0.01 ? null : basePosition;
                    status = targetPosition == null ? UnitStatus.IDLE : UnitStatus.RETURNING;
                    envoyerEvenementUnite(UnitEventType.CANCELLED, "Mission annulee par le repartiteur", reference);
                }
            }
            case ACCESS_GRANTED -> {
                if (currentIncident != null && currentIncident.id().equals(order.incident().id())) {
                    perimeterClearanceGranted = true;
                    if (status == UnitStatus.WAITING_ACCESS) {
                        status = UnitStatus.EN_ROUTE;
                        envoyerEvenementUnite(UnitEventType.STATUS, "Acces autorise");
                    }
                }
            }
        }
    }

    // Verifie si l'incident correspond a la mission courante ou reservee.
    private boolean correspondIncidentCourantOuReserve(String incidentId) {
        return (currentIncident != null && currentIncident.id().equals(incidentId))
                || (reservedIncident != null && reservedIncident.id().equals(incidentId));
    }

    // Envoie un evenement d'unite base sur la mission active.
    private void envoyerEvenementUnite(UnitEventType type, String detail) {
        Incident reference = currentIncident != null ? currentIncident : reservedIncident;
        envoyerEvenementUnite(type, detail, reference);
    }

    // Envoie un evenement d'unite avec sa reference d'incident.
    private void envoyerEvenementUnite(UnitEventType type, String detail, Incident reference) {
        String incidentId = reference != null ? reference.id() : "UNIT";
        UnitEvent event = new UnitEvent(incidentId, creerInstantane(), type, detail);
        ACLMessage inform = creerMessageObjet(ACLMessage.INFORM, event);
        inform.setConversationId(Topics.CONV_INCIDENT + incidentId);
        List<AID> dispatchers = AgentUtils.rechercherParService(this, Topics.DISPATCHER_SERVICE);
        dispatchers.forEach(inform::addReceiver);
        send(inform);
    }

    // Journalise un evenement lie au camion incendie.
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

    // Essaie de lire un objet contenu sans interrompre le flux.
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
