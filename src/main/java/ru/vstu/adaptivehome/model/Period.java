package ru.vstu.adaptivehome.model;

/** Период суток, используемый для контекстных режимов k(c) (раздел 2.3.2). */
public enum Period {
    MORNING("утро"), DAY("день"), EVENING("вечер"), NIGHT("ночь");

    private final String title;

    Period(String title) {
        this.title = title;
    }

    public String title() {
        return title;
    }

    public static Period of(double hour) {
        if (hour >= 6 && hour < 10) {
            return MORNING;
        }
        if (hour >= 10 && hour < 17) {
            return DAY;
        }
        if (hour >= 17 && hour < 23) {
            return EVENING;
        }
        return NIGHT;
    }

    public Period next() {
        return values()[(ordinal() + 1) % values().length];
    }

    /** Контекстный режим: период суток × тип дня (8 режимов). */
    public static int mode(double hour, boolean workday) {
        return of(hour).ordinal() * 2 + (workday ? 0 : 1);
    }

    public static String modeTitle(int mode) {
        return values()[mode / 2].title + ", " + (mode % 2 == 0 ? "будни" : "выходные");
    }

    public static final int MODES = 8;
}
