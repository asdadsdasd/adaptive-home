package ru.vstu.adaptivehome.model;

import java.util.List;

/**
 * Наблюдение системы управления на шаге t: то, что может предоставить реальный шлюз умного дома
 * (показания датчиков, счётчиков, состояния устройств и события ручного управления).
 * Скрытые величины модели (истинные предпочтения жильцов, параметры R и C) сюда не входят.
 */
public final class Observation {

    public static final int STEP_MINUTES = 5;
    public static final int STEPS_PER_DAY = 24 * 60 / STEP_MINUTES;
    public static final double STEP_HOURS = STEP_MINUTES / 60.0;

    public long step;
    public int day;
    public double hour;
    public boolean workday;

    public double outdoorTemp;
    public double tariff;
    public double heatPrice;

    public double[] zoneTemp;
    public double[] zoneLux;
    public boolean[] occupied;
    public boolean[] windowOpen;
    public int[] minutesSinceMotion;

    public double tankTemp;
    public double uncontrolledKw;

    /** Текущие команды устройств (после ручных вмешательств). */
    public int[] commands;
    /** Устройство находится под ручным управлением пользователя. */
    public boolean[] hold;
    /** Число шагов с момента выключения кондиционера в зоне. */
    public int[] acOffSteps;

    /** Ручные вмешательства с предыдущего шага. */
    public List<ManualEvent> manualEvents = List.of();

    /** Показания счётчиков за предыдущий шаг. */
    public double lastElectricKwh;
    public double lastHeatKwh;
    public double lastCost;
    public double hotWaterDrawKwh;

    public boolean anyoneDetected() {
        for (boolean o : occupied) {
            if (o) {
                return true;
            }
        }
        return false;
    }

    public int minutesSinceAnyMotion() {
        int m = Integer.MAX_VALUE;
        for (int v : minutesSinceMotion) {
            m = Math.min(m, v);
        }
        return m;
    }

    public int mode() {
        return Period.mode(hour, workday);
    }

    public String clock() {
        int minutes = (int) Math.round(hour * 60);
        return String.format("сутки %d, %02d:%02d", day + 1, minutes / 60 % 24, minutes % 60);
    }
}
