package sruu.util;

import jade.core.Agent;
import jade.core.AID;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.domain.FIPAException;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.UnreadableException;
import sruu.model.LogEvent;

import java.io.IOException;
import java.io.Serializable;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

public final class AgentUtils {
    // Empeche l'instanciation de cette classe utilitaire.
    private AgentUtils() {
    }

    // Enregistre un seul service dans l'annuaire JADE.
    public static void enregistrerService(Agent agent, String serviceType, String serviceName) {
        enregistrerServices(agent, List.of(serviceType), serviceName);
    }

    // Enregistre plusieurs services pour un agent dans l'annuaire JADE.
    public static void enregistrerServices(Agent agent, Collection<String> serviceTypes, String serviceName) {
        DFAgentDescription dfd = new DFAgentDescription();
        dfd.setName(agent.getAID());
        for (String serviceType : serviceTypes) {
            ServiceDescription sd = new ServiceDescription();
            sd.setType(serviceType);
            sd.setName(serviceName);
            dfd.addServices(sd);
        }
        try {
            DFService.register(agent, dfd);
        } catch (FIPAException e) {
            throw new IllegalStateException("Failed to register services " + serviceTypes, e);
        }
    }

    // Recherche les agents offrant un service donne.
    public static List<AID> rechercherParService(Agent agent, String serviceType) {
        DFAgentDescription template = new DFAgentDescription();
        ServiceDescription sd = new ServiceDescription();
        sd.setType(serviceType);
        template.addServices(sd);
        try {
            DFAgentDescription[] result = DFService.search(agent, template);
            List<AID> aids = new ArrayList<>();
            for (DFAgentDescription description : result) {
                aids.add(description.getName());
            }
            return aids;
        } catch (FIPAException e) {
            throw new IllegalStateException("DF search failed for " + serviceType, e);
        }
    }

    // Construit un message ACL contenant un objet serialisable personnalise.
    public static ACLMessage creerMessageInformationObjet(int performative, String language, String ontology, Object payload) {
        ACLMessage message = new ACLMessage(performative);
        message.setLanguage(language);
        message.setOntology(ontology);
        try {
            message.setContentObject((java.io.Serializable) payload);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return message;
    }

    // Construit un message ACL avec la langue et l'ontologie du projet.
    public static ACLMessage creerMessageObjet(int performative, Serializable payload) {
        ACLMessage message = new ACLMessage(performative);
        message.setLanguage(Topics.LANGUAGE);
        message.setOntology(Topics.ONTOLOGY);
        try {
            message.setContentObject(payload);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return message;
    }

    // Lit le contenu objet d'un message ACL.
    public static Object lireObjet(ACLMessage message) {
        try {
            return message.getContentObject();
        } catch (UnreadableException e) {
            throw new IllegalStateException("Unreadable ACL payload", e);
        }
    }

    // Transmet un evenement au journal central du systeme.
    public static void envoyerJournal(Agent agent, String category, String referenceId, String message) {
        List<AID> loggers = rechercherParService(agent, Topics.LOGGER_SERVICE);
        for (AID logger : loggers) {
            ACLMessage msg = new ACLMessage(ACLMessage.INFORM);
            msg.addReceiver(logger);
            try {
                msg.setContentObject(LogEvent.creerMaintenant(agent.getLocalName(), category, referenceId, message));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
            agent.send(msg);
        }
    }
}
