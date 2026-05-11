package sruu.model;

import java.io.Serializable;
import java.time.Instant;

public record LogEvent(
        Instant timestamp,
        String source,
        String category,
        String referenceId,
        String message
) implements Serializable {
    // Cree un evenement journalise horodate a l'instant courant.
    public static LogEvent creerMaintenant(String source, String category, String referenceId, String message) {
        return new LogEvent(Instant.now(), source, category, referenceId, message);
    }
}
