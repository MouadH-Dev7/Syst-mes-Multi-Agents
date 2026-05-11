package sruu.model;

import java.io.Serializable;

public record HospitalRequest(
        String incidentId,
        String ambulanceName,
        Position ambulancePosition
) implements Serializable {
}
