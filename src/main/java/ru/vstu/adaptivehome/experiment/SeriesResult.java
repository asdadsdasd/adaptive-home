package ru.vstu.adaptivehome.experiment;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;

/**
 * Итоги серии повторений эксперимента с разными зёрнами генератора: по каждой стратегии — среднее,
 * стандартное отклонение и 95 % доверительный интервал критериев, а также парное сравнение предлагаемого
 * метода с остальными стратегиями (в каждом повторении все стратегии работают в одинаковых условиях).
 */
public final class SeriesResult {

    /** Критерии качества раздела 2.1.3, по которым выполняется сравнение. */
    public enum Metric {
        COST("Затраты, руб.", s -> s.cost),
        SAVING("Экономия, %", s -> s.savingPercent),
        DISCOMFORT("Дискомфорт/сут", s -> s.discomfortPerDay),
        INTERVENTIONS("Вмешательства/сут", s -> s.interventionsPerDay),
        VIOLATIONS("Нарушения", s -> s.violations),
        MS_PER_STEP("мс/шаг", s -> s.msPerStep);

        public final String title;
        final ToDoubleFunction<StrategyResult> value;

        Metric(String title, ToDoubleFunction<StrategyResult> value) {
            this.title = title;
            this.value = value;
        }

        /** Метрики, по которым проверяется значимость различий (меньше — лучше). */
        public static List<Metric> compared() {
            return List.of(COST, DISCOMFORT, INTERVENTIONS, VIOLATIONS);
        }
    }

    /** Сводка метрики по повторениям. */
    public record Summary(double mean, double sd, double ci95, double min, double max) {
        static Summary of(double[] x) {
            double min = Double.POSITIVE_INFINITY;
            double max = Double.NEGATIVE_INFINITY;
            for (double v : x) {
                min = Math.min(min, v);
                max = Math.max(max, v);
            }
            return new Summary(Stats.mean(x), Stats.sd(x), Stats.ci95(x), min, max);
        }
    }

    /**
     * Парное сравнение предлагаемого метода со стратегией по одной метрике.
     *
     * @param meanDiff   среднее разности «метод − стратегия» (отрицательное — метод лучше)
     * @param wins       число повторений, в которых метод строго лучше
     * @param pWilcoxon  p-значение критерия знаковых рангов Уилкоксона
     * @param pStudent   p-значение парного t-критерия Стьюдента
     */
    public record Comparison(String strategyId, String strategyTitle, Metric metric, double meanDiff,
                             double relativeDiffPercent, int wins, int runs, double pWilcoxon, double pStudent) {
        public boolean significant(double alpha) {
            return pWilcoxon < alpha;
        }
    }

    public static final class StrategySeries {
        public String id;
        public String title;
        public boolean ablation;
        public Map<Metric, double[]> values = new LinkedHashMap<>();
        public Map<Metric, Summary> summary = new LinkedHashMap<>();
        /** Время адаптации τ_ad по повторениям (null — не адаптировалась или неприменимо). */
        public List<Integer> adaptationDays = new ArrayList<>();
        public boolean adaptationApplicable;
    }

    public String seriesId;
    public String presetName;
    public int evalDays;
    public List<Long> seeds = new ArrayList<>();
    public double alpha = 0.05;
    public double durationSeconds;
    public List<StrategySeries> strategies = new ArrayList<>();
    public List<Comparison> comparisons = new ArrayList<>();
    /** Идентификаторы сохранённых результатов отдельных повторений. */
    public List<String> runIds = new ArrayList<>();

    public StrategySeries strategy(String id) {
        return strategies.stream().filter(s -> s.id.equals(id)).findFirst().orElse(null);
    }

    /** Свести результаты повторений: runs.get(k) — эксперимент с зерном seeds.get(k). */
    static SeriesResult build(String seriesId, List<ExperimentResult> runs, List<Long> seeds) {
        SeriesResult res = new SeriesResult();
        res.seriesId = seriesId;
        res.seeds.addAll(seeds);
        ExperimentResult first = runs.getFirst();
        res.presetName = first.presetName;
        res.evalDays = first.evalDays;
        for (ExperimentResult r : runs) {
            res.runIds.add(r.runId);
        }
        int n = runs.size();
        for (StrategyResult s0 : first.strategies) {
            StrategySeries ss = new StrategySeries();
            ss.id = s0.id;
            ss.title = s0.title;
            ss.ablation = s0.ablation;
            ss.adaptationApplicable = s0.adaptationApplicable;
            for (Metric m : Metric.values()) {
                double[] x = new double[n];
                for (int k = 0; k < n; k++) {
                    x[k] = m.value.applyAsDouble(runs.get(k).strategy(s0.id));
                }
                ss.values.put(m, x);
                ss.summary.put(m, Summary.of(x));
            }
            for (ExperimentResult r : runs) {
                ss.adaptationDays.add(r.strategy(s0.id).adaptationDays);
            }
            res.strategies.add(ss);
        }

        StrategySeries proposed = res.strategy(Strategy.PROPOSED.name());
        if (proposed == null) {
            return res;
        }
        for (StrategySeries other : res.strategies) {
            if (other == proposed) {
                continue;
            }
            for (Metric m : Metric.compared()) {
                double[] a = proposed.values.get(m);
                double[] b = other.values.get(m);
                int wins = 0;
                for (int k = 0; k < n; k++) {
                    if (a[k] < b[k]) {
                        wins++;
                    }
                }
                double diff = Stats.mean(a) - Stats.mean(b);
                double base = Stats.mean(b);
                double rel = base == 0 ? 0 : diff / Math.abs(base) * 100;
                res.comparisons.add(new Comparison(other.id, other.title, m, diff, rel, wins, n,
                        Stats.wilcoxon(a, b), Stats.pairedT(a, b)));
            }
        }
        return res;
    }
}
