package sruu.model;

import java.io.Serializable;

public record RouteRequest(
        String incidentId,
        String unitName,
        Position from,
        Position to,
        long timeoutMillis
) implements Serializable {
}
