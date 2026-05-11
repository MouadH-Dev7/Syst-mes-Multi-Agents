package sruu.model;

import java.io.Serializable;

public record RouteDirective(
        String incidentId,
        String unitName,
        long expiresAtEpochMillis
) implements Serializable {
}
