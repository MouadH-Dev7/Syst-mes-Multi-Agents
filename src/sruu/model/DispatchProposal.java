package sruu.model;

import java.io.Serializable;

public record DispatchProposal(
        String incidentId,
        UnitSnapshot snapshot,
        boolean canHandle,
        double etaMinutes,
        double localConfidence
) implements Serializable {
}
