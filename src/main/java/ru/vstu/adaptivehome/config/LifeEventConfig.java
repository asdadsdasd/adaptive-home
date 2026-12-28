package ru.vstu.adaptivehome.config;

import ru.vstu.adaptivehome.model.Period;

import java.util.List;

/**
 * Смена режима жизни на тестовом интервале.
 *
 * @param type         NONE, REMOTE_WORK, PREFERENCE_SHIFT, VACATION или LATE_SCHEDULE
 * @param day          сутки тестового интервала (с нуля), с которых действует событие
 * @param magnitude    величина: сдвиг предпочтений (°C) или сдвиг распорядка (ч)
 * @param durationDays длительность события (0 — до конца интервала)
 * @param periods      периоды суток, к которым относится сдвиг предпочтений (null или пусто — все)
 */
public record LifeEventConfig(String type, int day, double magnitude, int durationDays, List<Period> periods) {

    public LifeEventConfig(String type, int day, double magnitude, int durationDays) {
        this(type, day, magnitude, durationDays, null);
    }

    /** Действует ли сдвиг предпочтений в данном периоде суток. */
    public boolean affects(Period period) {
        return periods == null || periods.isEmpty() || periods.contains(period);
    }

    public boolean isNone() {
        return type == null || "NONE".equals(type);
    }

    public boolean activeOn(int evalDay) {
        if (isNone() || evalDay < day) {
            return false;
        }
        return durationDays <= 0 || evalDay < day + durationDays;
    }

    public static LifeEventConfig none() {
        return new LifeEventConfig("NONE", 0, 0, 0);
    }
}
