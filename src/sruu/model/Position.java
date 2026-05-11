package sruu.model;

import java.io.Serializable;

public record Position(double x, double y) implements Serializable {
    // Calcule la distance euclidienne entre deux positions.
    public double calculerDistance(Position other) {
        double dx = x - other.x;
        double dy = y - other.y;
        return Math.sqrt(dx * dx + dy * dy);
    }

    // Avance progressivement vers une cible selon la distance autorisee.
    public Position avancerVers(Position target, double distance) {
        double total = calculerDistance(target);
        if (total <= distance || total == 0.0) {
            return target;
        }
        double ratio = distance / total;
        return new Position(x + (target.x - x) * ratio, y + (target.y - y) * ratio);
    }

    @Override
    // Formate la position pour l'affichage dans les journaux.
    public String toString() {
        return "(%.1f, %.1f)".formatted(x, y);
    }
}
