package sruu.model;

import java.io.Serializable;

public record DispatchOrder(
        Incident incident,
        DispatchCommand command,
        boolean waitForPerimeterClearance
) implements Serializable {
}
