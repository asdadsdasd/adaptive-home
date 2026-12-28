package ru.vstu.adaptivehome.experiment;

import com.fasterxml.jackson.annotation.JsonIgnore;
import ru.vstu.adaptivehome.control.ControllerInsights;

import java.util.LinkedHashMap;
import java.util.Map;

/** Результаты одной стратегии на тестовом интервале (критерии раздела 2.1.3). */
public final class StrategyResult {

    public String id;
    public String title;
    public String description;
    /** Стратегия адаптируется к пользователю в процессе работы. */
    public boolean adaptive;
    public boolean ablation;

    /** Суммарные показатели за тестовый интервал. */
    public double cost;
    public double electricKwh;
    public double heatKwh;
    /** Относительная экономия ΔE = (E_base − E) / E_base · 100 %. */
    public double savingPercent;
    /** Средний дискомфорт в сутки по составляющим и сводный. */
    public double discomfortTempPerDay;
    public double discomfortLightPerDay;
    public double discomfortWaterPerDay;
    public double discomfortPerDay;
    /** Среднее число ручных вмешательств в сутки Ī. */
    public double interventionsPerDay;
    public int interventionsTotal;
    /** Ручные вмешательства по типам устройств. */
    public Map<String, Integer> interventionsByDevice = new LinkedHashMap<>();
    /** Число нарушений жёстких ограничений N_viol и разбивка по правилам. */
    public int violations;
    public Map<String, Integer> violationsByRule = new LinkedHashMap<>();
    public double peakPowerKw;
    /** Время адаптации τ_ad, сутки (null — не адаптировалась или события нет). */
    public Integer adaptationDays;
    public boolean adaptationApplicable;
    public double interventionsBeforeEvent;
    public double interventionsAfterEvent;
    /** Вычислительные затраты на один шаг управления, мс. */
    public double msPerStep;

    public double[] dailyCost;
    public double[] dailyDiscomfort;
    public double[] dailyInterventions;
    /** Вмешательства в работу отопления и кондиционирования по суткам (для τ_ad). */
    public double[] dailyClimateInterventions;
    public double[] dailyViolations;
    /** Сумма |μ̂ − μ| по шагам и отапливаемым зонам, в которых есть люди, по суткам, °C (null — модели нет). */
    public double[] dailyPreferenceErrorSum;
    /** Число слагаемых в dailyPreferenceErrorSum по суткам. */
    public int[] dailyPreferenceErrorCount;

    public ControllerInsights insights;

    @JsonIgnore
    public transient Trace trace;

    /** Пошаговые ряды тестового интервала для графиков суточного хода. */
    public static final class Trace {
        public final float[][] temp;
        public final float[][] setpoint;
        public final byte[][] occupied;
        public final float[] power;
        public final float[] cost;
        public final short[] interventions;

        Trace(int zones, int steps) {
            temp = new float[zones][steps];
            setpoint = new float[zones][steps];
            occupied = new byte[zones][steps];
            power = new float[steps];
            cost = new float[steps];
            interventions = new short[steps];
        }
    }
}
