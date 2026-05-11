package sruu.model;

import java.io.Serializable;

public record UnitEvent(
        String incidentId,
        UnitSnapshot snapshot,
        UnitEventType type,
        String detail
) implements Serializable {
}
