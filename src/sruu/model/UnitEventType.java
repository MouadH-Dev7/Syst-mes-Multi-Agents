package sruu.model;

import java.io.Serializable;

public enum UnitEventType implements Serializable {
    READY,
    STATUS,
    ARRIVED,
    RESOLVED,
    ABORTED,
    PERIMETER_SECURED,
    CANCELLED
}
