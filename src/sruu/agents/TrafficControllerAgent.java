package sruu.agents;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;
import sruu.model.RouteDirective;
import sruu.model.RouteRequest;
import sruu.util.AgentUtils;
import sruu.util.Topics;

import java.io.Serializable;

public class TrafficControllerAgent extends Agent {
    @Override
    // Initialise l'agent charge de gerer les corridors d'urgence.
    protected void setup() {
        AgentUtils.enregistrerService(this, Topics.TRAFFIC_SERVICE, getLocalName());
        addBehaviour(new CyclicBehaviour() {
            @Override
            // Traite les demandes de priorite routiere des unites engagees.
            public void action() {
                ACLMessage request = receive(MessageTemplate.MatchPerformative(ACLMessage.REQUEST));
                if (request == null) {
                    block();
                    return;
                }

                Object payload = AgentUtils.lireObjet(request);
                if (!(payload instanceof RouteRequest routeRequest)) {
                    return;
                }

                long expiresAt = System.currentTimeMillis() + routeRequest.timeoutMillis();
                RouteDirective directive = new RouteDirective(routeRequest.incidentId(), routeRequest.unitName(), expiresAt);

                ACLMessage unitMessage = creerMessageObjet(ACLMessage.INFORM, directive);
                unitMessage.setConversationId(Topics.CONV_ROUTE + routeRequest.incidentId());
                unitMessage.addReceiver(new AID(routeRequest.unitName(), AID.ISLOCALNAME));
                send(unitMessage);

                ACLMessage reply = creerMessageObjet(ACLMessage.INFORM, directive);
                reply.setConversationId(Topics.CONV_ROUTE + routeRequest.incidentId());
                reply.addReceiver(request.getSender());
                send(reply);

                journaliserEvenement("TRAFFIC", routeRequest.incidentId(),
                        "Couloir d'urgence ouvert pour %s jusqu'a %d".formatted(
                                routeRequest.unitName(), expiresAt));
            }
        });
    }

    // Ecrit un evenement de circulation dans le journal du systeme.
    private void journaliserEvenement(String category, String referenceId, String message) {
        AgentUtils.envoyerJournal(this, category, referenceId, message);
    }

    // Fabrique un message ACL contenant un objet serialisable.
    private ACLMessage creerMessageObjet(int performative, Serializable payload) {
        return AgentUtils.creerMessageObjet(performative, payload);
    }
}
