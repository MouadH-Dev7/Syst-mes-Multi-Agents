package sruu.agents;

import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.OneShotBehaviour;
import jade.lang.acl.ACLMessage;
import jade.lang.acl.UnreadableException;
import sruu.model.LogEvent;
import sruu.util.AgentUtils;
import sruu.util.Topics;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

public class IncidentLoggerAgent extends Agent {
    private final List<LogEvent> events = new ArrayList<>();

    @Override
    // Initialise le journalisateur et memorise tous les evenements recus.
    protected void setup() {
        AgentUtils.enregistrerService(this, Topics.LOGGER_SERVICE, getLocalName());
        addBehaviour(new CyclicBehaviour() {
            @Override
            // Recoit un evenement et l'ajoute a l'historique du journal.
            public void action() {
                ACLMessage message = receive();
                if (message == null) {
                    block();
                    return;
                }
                LogEvent event = lireContenu(message, LogEvent.class);
                events.add(event);
                System.out.println("[%s] %s %s %s".formatted(
                        event.timestamp(), traduireCategorie(event.category()), event.referenceId(), event.message()));
            }
        });
        addBehaviour(new OneShotBehaviour() {
            @Override
            // Journalise la mise en ligne initiale du logger.
            public void action() {
                journaliserEvenement("SYSTEM", "LOGGER", "Journaliseur en ligne");
            }
        });
    }

    @Override
    // Ecrit les rapports finaux avant l'arret de l'agent.
    protected void takeDown() {
        try {
            ecrireRapports();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    // Genere les fichiers de log detaille et de synthese.
    private void ecrireRapports() throws IOException {
        if (events.isEmpty()) {
            return;
        }

        Files.createDirectories(Path.of("logs"));
        Path logFile = Path.of("logs", "incident-log.txt");
        Path reportFile = Path.of("logs", "incident-report.txt");

        List<LogEvent> ordered = events.stream()
                .sorted(Comparator.comparing(LogEvent::timestamp))
                .toList();
        Files.write(logFile, ordered.stream()
                .map(event -> "%s | %s | %s | %s | %s".formatted(
                        event.timestamp(), event.source(), traduireCategorie(event.category()), event.referenceId(), event.message()))
                .toList());

        Map<String, List<LogEvent>> byIncident = ordered.stream()
                .filter(event -> event.referenceId() != null && event.referenceId().startsWith("INC-"))
                .collect(Collectors.groupingBy(LogEvent::referenceId));

        long unresolved = byIncident.values().stream()
                .filter(list -> list.stream().noneMatch(event -> event.category().equals("RESOLVED")))
                .count();

        List<Long> responseTimes = byIncident.values().stream()
                .map(list -> calculerDureeEntreCategories(list, "INCIDENT_CREATED", Set.of("ARRIVAL", "RESOLVED")))
                .filter(value -> value != null)
                .toList();

        List<Long> resolutionTimes = byIncident.values().stream()
                .map(list -> calculerDureeEntreCategories(list, "INCIDENT_CREATED", Set.of("RESOLVED")))
                .filter(value -> value != null)
                .toList();

        double meanResponse = responseTimes.stream().mapToLong(Long::longValue).average().orElse(0.0);
        double meanResolution = resolutionTimes.stream().mapToLong(Long::longValue).average().orElse(0.0);
        long aborts = ordered.stream()
                .filter(event -> event.category().equals("ABORT"))
                .map(LogEvent::referenceId)
                .filter(referenceId -> referenceId != null && referenceId.startsWith("INC-"))
                .collect(Collectors.toCollection(LinkedHashSet::new))
                .size();

        List<String> report = new ArrayList<>();
        report.add("Rapport structure des incidents");
        report.add("Nombre total d'evenements : " + ordered.size());
        report.add("Incidents suivis : " + byIncident.size());
        report.add("Incidents resolus : " + resolutionTimes.size());
        report.add("Incidents non resolus : " + unresolved);
        report.add("Evenements d'abandon : " + aborts);
        report.add("Temps moyen de reponse jusqu'a l'arrivee (s) : %.2f".formatted(meanResponse));
        report.add("Temps moyen de resolution (s) : %.2f".formatted(meanResolution));
        report.add("");
        report.add("Incidents :");
        for (Map.Entry<String, List<LogEvent>> entry : byIncident.entrySet()) {
            report.add("- " + entry.getKey());
            for (LogEvent event : entry.getValue().stream()
                    .sorted(Comparator.comparing(LogEvent::timestamp))
                    .toList()) {
                report.add("  * %s | %s | %s".formatted(
                        event.timestamp(), traduireCategorie(event.category()), event.message()));
            }
        }
        Files.write(reportFile, report);
    }

    // Traduit les categories techniques vers des libelles francais pour l'affichage des logs.
    private String traduireCategorie(String category) {
        return switch (category) {
            case "SYSTEM" -> "SYSTEME";
            case "INCIDENT_CREATED" -> "INCIDENT_CREE";
            case "DISPATCH" -> "REPARTITION";
            case "PROPOSAL" -> "PROPOSITION";
            case "ASSIGNMENT" -> "AFFECTATION";
            case "REASSIGNMENT" -> "REAFFECTATION";
            case "TRAFFIC" -> "CIRCULATION";
            case "ARRIVAL" -> "ARRIVEE";
            case "PERIMETER" -> "PERIMETRE";
            case "RESOLVED" -> "RESOLU";
            case "ABORT" -> "ABANDON";
            case "MEDICAL" -> "MEDICAL";
            case "STATUS" -> "STATUT";
            case "FAILED" -> "ECHEC";
            default -> category;
        };
    }

    // Calcule la duree en secondes entre deux categories d'evenements.
    private Long calculerDureeEntreCategories(List<LogEvent> events, String startCategory, Set<String> endCategories) {
        Instant start = events.stream()
                .filter(event -> event.category().equals(startCategory))
                .map(LogEvent::timestamp)
                .findFirst()
                .orElse(null);
        Instant end = events.stream()
                .filter(event -> endCategories.contains(event.category()) && "dispatcher".equals(event.source()))
                .map(LogEvent::timestamp)
                .findFirst()
                .orElse(null);
        if (start == null || end == null) {
            return null;
        }
        return Duration.between(start, end).toSeconds();
    }

    // Ecrit un evenement interne du logger dans le journal central.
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
}
