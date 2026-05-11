package sruu.model;

import java.io.Serializable;
import java.time.Instant;

public class Incident implements Serializable {
    private final String id;
    private final IncidentType type;
    private final int severity;
    private final Position position;
    private final Instant createdAt;
    private IncidentStatus status;
    private String assignedUnit;
    private Instant resolvedAt;

    // Construit un incident avec son etat initial.
    public Incident(String id, IncidentType type, int severity, Position position) {
        this.id = id;
        this.type = type;
        this.severity = severity;
        this.position = position;
        this.createdAt = Instant.now();
        this.status = IncidentStatus.NEW;
    }

    // Retourne l'identifiant unique de l'incident.
    public String id() { return id; }
    // Retourne le type d'incident detecte.
    public IncidentType type() { return type; }
    // Retourne le niveau de gravite de l'incident.
    public int severity() { return severity; }
    // Retourne la position geographique de l'incident.
    public Position position() { return position; }
    // Retourne la date de creation de l'incident.
    public Instant createdAt() { return createdAt; }
    // Retourne le statut courant de l'incident.
    public IncidentStatus status() { return status; }
    // Retourne l'unite actuellement assignee a l'incident.
    public String assignedUnit() { return assignedUnit; }
    // Retourne la date de resolution lorsque l'incident est termine.
    public Instant resolvedAt() { return resolvedAt; }

    // Met a jour le statut courant de l'incident.
    public void definirStatut(IncidentStatus status) {
        this.status = status;
    }

    // Memorise l'unite affectee a l'incident.
    public void definirUniteAssignee(String assignedUnit) {
        this.assignedUnit = assignedUnit;
    }

    // Marque l'incident comme resolu et fixe l'horodatage de fin.
    public void marquerResolu() {
        this.status = IncidentStatus.RESOLVED;
        this.resolvedAt = Instant.now();
    }
}
