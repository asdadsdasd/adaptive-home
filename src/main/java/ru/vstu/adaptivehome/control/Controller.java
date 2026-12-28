package ru.vstu.adaptivehome.control;

import ru.vstu.adaptivehome.model.Observation;

/**
 * Стратегия управления. Получает только наблюдение, доступное реальному шлюзу умного дома,
 * поэтому одна и та же реализация работает и в среде моделирования, и с реальными устройствами.
 */
public interface Controller extends AutoCloseable {

    String id();

    String title();

    /** Выбрать команды всем устройствам (индексы в множествах A_j). */
    int[] decide(Observation obs);

    /** Вызывается в конце каждых суток. */
    default void endOfDay(int day) {
    }

    /** Внутренние показатели стратегии для отчёта (может быть null). */
    default ControllerInsights insights() {
        return null;
    }

    @Override
    default void close() {
    }
}
