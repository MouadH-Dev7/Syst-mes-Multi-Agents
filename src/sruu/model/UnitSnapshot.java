package sruu.model;

import java.io.Serializable;
import java.util.Set;

public record UnitSnapshot(
        String unitName,
        String unitKind,
        Position position,
        UnitStatus status,
        Set<Capability> capabilities,
        int workload,
        int completedMissions,
        double speed
) implements Serializable {
}
