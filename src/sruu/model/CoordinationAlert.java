package sruu.model;

import java.io.Serializable;

public record CoordinationAlert(
        String category,
        String referenceId,
        String message
) implements Serializable {
}
