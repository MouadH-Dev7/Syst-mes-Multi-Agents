package sruu.agents;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.MessageTemplate;
import sruu.model.CoordinationAlert;
import sruu.model.HospitalAssignment;
import sruu.model.HospitalRequest;
import sruu.model.Position;
import sruu.util.AgentUtils;
import sruu.util.Topics;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

public class MedicalCoordinatorAgent extends Agent {
    private final List<Hospital> hospitals = new ArrayList<>();

    @Override
    // Initialise la liste des hopitaux et ecoute les demandes d'orientation.
    protected void setup() {
        hospitals.add(new Hospital("CHU-Central", new Position(7, 4), 2));
        hospitals.add(new Hospital("Hopital-Nord", new Position(4, 16), 1));
        hospitals.add(new Hospital("Clinique-Est", new Position(16, 8), 1));
        AgentUtils.enregistrerService(this, Topics.MEDICAL_COORDINATOR_SERVICE, getLocalName());

        addBehaviour(new CyclicBehaviour() {
            @Override
            // Choisit l'hopital disponible le plus proche pour une ambulance.
            public void action() {
                ACLMessage request = receive(MessageTemplate.MatchPerformative(ACLMessage.REQUEST));
                if (request == null) {
                    block();
                    return;
                }

                Object payload = AgentUtils.lireObjet(request);
                if (!(payload instanceof HospitalRequest hospitalRequest)) {
                    return;
                }

                HospitalAssignment assignment = hospitals.stream()
                        .filter(hospital -> hospital.remainingBeds > 0)
                        .min((left, right) -> Double.compare(
                                left.position.calculerDistance(hospitalRequest.ambulancePosition()),
                                right.position.calculerDistance(hospitalRequest.ambulancePosition())))
                        .map(hospital -> {
                            hospital.remainingBeds--;
                            return new HospitalAssignment(
                                    hospital.name, hospital.position, hospital.remainingBeds, false);
                        })
                        .orElse(new HospitalAssignment("SATURATED", null, 0, true));

                int performative = assignment.saturated() ? ACLMessage.FAILURE : ACLMessage.INFORM;
                ACLMessage reply = creerMessageObjet(performative, assignment);
                reply.setConversationId(Topics.CONV_HOSPITAL + hospitalRequest.incidentId());
                reply.addReceiver(request.getSender());
                send(reply);

                if (assignment.saturated()) {
                    alerterRepartiteur(new CoordinationAlert(
                            "MEDICAL",
                            hospitalRequest.incidentId(),
                            "Tous les hopitaux sont satures pour l'incident " + hospitalRequest.incidentId()));
                    journaliserEvenement("MEDICAL", hospitalRequest.incidentId(), "Reseau hospitalier sature");
                }
            }
        });
    }

    // Informe le repartiteur d'une alerte de coordination medicale.
    private void alerterRepartiteur(CoordinationAlert alert) {
        List<AID> dispatchers = AgentUtils.rechercherParService(this, Topics.DISPATCHER_SERVICE);
        if (dispatchers.isEmpty()) {
            return;
        }
        ACLMessage inform = creerMessageObjet(ACLMessage.INFORM, alert);
        inform.setConversationId(Topics.CONV_ALERT + alert.referenceId());
        dispatchers.forEach(inform::addReceiver);
        send(inform);
    }

    private static class Hospital {
        private final String name;
        private final Position position;
        private int remainingBeds;

        // Cree une representation interne d'un hopital et de sa capacite.
        private Hospital(String name, Position position, int remainingBeds) {
            this.name = name;
            this.position = position;
            this.remainingBeds = remainingBeds;
        }
    }

    // Ecrit un evenement medical dans le journal central.
    private void journaliserEvenement(String category, String referenceId, String message) {
        AgentUtils.envoyerJournal(this, category, referenceId, message);
    }

    // Fabrique un message ACL contenant un objet serialisable.
    private ACLMessage creerMessageObjet(int performative, Serializable payload) {
        return AgentUtils.creerMessageObjet(performative, payload);
    }
}
