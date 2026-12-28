package ru.vstu.adaptivehome.control;

/**
 * Статистика по получасовым интервалам суток отдельно для будней и выходных (раздел 2.3.2):
 * экспоненциально сглаженная вероятность события и средняя величина. Используется для прогноза
 * присутствия в зонах и разбора горячей воды.
 */
public final class SlotStatistics {

    public static final int SLOTS = 48;

    private final double[][] probability = new double[2][SLOTS];
    private final double[][] amount = new double[2][SLOTS];
    private final double rate;

    /**
     * @param prior    начальная вероятность события в каждом интервале
     * @param baseRate скорость обучения α (доля нового наблюдения)
     */
    public SlotStatistics(double prior, double baseRate) {
        this.rate = baseRate;
        for (double[] row : probability) {
            java.util.Arrays.fill(row, prior);
        }
    }

    public static int slot(double hour) {
        int s = (int) Math.floor(hour * 2);
        return ((s % SLOTS) + SLOTS) % SLOTS;
    }

    private static int dayType(boolean workday) {
        return workday ? 0 : 1;
    }

    /** Учёт наблюдения: произошло ли событие на шаге и его величина. */
    public void observe(double hour, boolean workday, boolean happened, double value) {
        double a = rate;
        int d = dayType(workday);
        int s = slot(hour);
        probability[d][s] += a * ((happened ? 1 : 0) - probability[d][s]);
        if (happened) {
            amount[d][s] += Math.max(a, 0.2) * (value - amount[d][s]);
        }
    }

    public double probability(double hour, boolean workday) {
        return probability[dayType(workday)][slot(hour)];
    }

    public double amount(double hour, boolean workday) {
        return amount[dayType(workday)][slot(hour)];
    }

    public double rate() {
        return rate;
    }
}
