package sruu.agents;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.WakerBehaviour;
import jade.lang.acl.ACLMessage;
import sruu.model.Incident;
import sruu.model.IncidentType;
import sruu.model.Position;
import sruu.util.AgentUtils;
import sruu.util.Topics;

import java.io.Serializable;
import java.util.List;
import java.util.UUID;

public class SensorAgent extends Agent {
    @Override
    // Initialise le capteur et programme l'emission d'un incident.
    protected void setup() {
        Object[] args = getArguments();
        Position position = new Position(Double.parseDouble(args[0].toString()), Double.parseDouble(args[1].toString()));
        IncidentType type = IncidentType.valueOf(args[2].toString());
        int severity = Integer.parseInt(args[3].toString());
        long delay = Long.parseLong(args[4].toString());

        addBehaviour(new WakerBehaviour(this, delay) {
            @Override
            // Declenche l'envoi de l'incident apres le delai configure.
            protected void onWake() {
                emettreIncident(position, type, severity);
            }
        });
    }

    // Cree puis envoie un incident au repartiteur central.
    private void emettreIncident(Position position, IncidentType type, int severity) {
        List<AID> dispatchers = AgentUtils.rechercherParService(this, Topics.DISPATCHER_SERVICE);
        if (dispatchers.isEmpty()) {
            return;
        }
        Incident incident = new Incident("INC-" + UUID.randomUUID().toString().substring(0, 8), type, severity, position);
        ACLMessage inform = creerMessageObjet(ACLMessage.INFORM, incident);
        inform.setConversationId(Topics.CONV_INCIDENT + incident.id());
        dispatchers.forEach(inform::addReceiver);
        send(inform);
        journaliserEvenement("INCIDENT_CREATED", incident.id(),
                "Capteur : incident %s emis, gravite=%d, position=%s".formatted(type, severity, position));
    }

    // Ecrit un evenement dans le journal du systeme.
    private void journaliserEvenement(String category, String referenceId, String message) {
        AgentUtils.envoyerJournal(this, category, referenceId, message);
    }

    // Fabrique un message ACL transportant un objet serialisable.
    private ACLMessage creerMessageObjet(int performative, Serializable payload) {
        return AgentUtils.creerMessageObjet(performative, payload);
    }
}
