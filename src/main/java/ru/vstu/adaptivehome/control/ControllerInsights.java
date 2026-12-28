package ru.vstu.adaptivehome.control;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Внутренние показатели адаптивной стратегии для отчёта и интерфейса. */
public final class ControllerInsights {

    /** Запись журнала объяснений (раздел 2.3.8). */
    public record Explanation(long step, int day, String time, String device, String from, String to, String text,
                              boolean shield) {
    }

    /** Строка таблицы «оценка предпочтения — истинное значение». */
    public record PreferenceRow(String zone, String mode, double estimate, double sigma, Double truth) {
    }

    /** Строка таблицы идентифицированных параметров тепловой модели зоны. */
    public record ThermalRow(String zone, double resistancePrior, double capacityPrior, double resistance,
                             double capacity, double resistanceTrue, double capacityTrue) {
    }

    public final List<Double> lambdaByDay = new ArrayList<>();
    public final List<Double> agentDiscomfortByDay = new ArrayList<>();
    /** Среднеквадратичная ошибка прогноза скорости изменения температуры по суткам, °C/ч. */
    public final List<Double> predictionErrorByDay = new ArrayList<>();
    /** Оценка постоянной времени RC по суткам для каждой зоны с отопительным прибором, ч. */
    public final List<double[]> timeConstantByDay = new ArrayList<>();
    public final List<Explanation> explanations = new ArrayList<>();
    public List<PreferenceRow> preferences = new ArrayList<>();
    public List<ThermalRow> thermalModel = new ArrayList<>();
    public Map<String, Integer> shieldRuleHits;
    public long shieldCorrections;
    public long arbiterCorrections;
    /** Мощность совместного пространства действий Π|A_j|. */
    public double jointActions;
    /** Число вариантов плана, оцениваемых на одном шаге управления. */
    public long plansPerStep;
}
