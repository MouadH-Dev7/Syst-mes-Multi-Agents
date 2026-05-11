package sruu.model;

import java.io.Serializable;

public record HospitalAssignment(
        String hospitalName,
        Position hospitalPosition,
        int remainingBeds,
        boolean saturated
) implements Serializable {
}
