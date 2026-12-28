package ru.vstu.adaptivehome.config;

/** Назначение зоны: определяет, в какое время в ней находятся жильцы. */
public enum ZoneRole {
    LIVING, BEDROOM, OFFICE, KITCHEN, CORRIDOR;

    public static boolean isKnown(String role) {
        for (ZoneRole r : values()) {
            if (r.name().equals(role)) {
                return true;
            }
        }
        return false;
    }
}
