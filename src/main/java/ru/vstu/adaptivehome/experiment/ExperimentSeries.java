package ru.vstu.adaptivehome.experiment;

import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.SimulationConfig;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;

/**
 * Серия повторений эксперимента: один и тот же сценарий моделируется с зёрнами seed, seed + 1, …,
 * seed + n − 1. В каждом повторении все стратегии работают в одинаковых внешних условиях (метод общих
 * случайных чисел), поэтому результаты повторений сравниваются парными критериями.
 */
public final class ExperimentSeries {

    /** Минимальное число повторений, при котором критерий Уилкоксона может дать p &lt; 0,05. */
    public static final int MIN_REPEATS_FOR_WILCOXON = 6;

    private ExperimentSeries() {
    }

    public static List<Long> seeds(long base, int repeats) {
        List<Long> seeds = new ArrayList<>();
        for (int k = 0; k < repeats; k++) {
            seeds.add(base + k);
        }
        return seeds;
    }

    public static SeriesResult run(ExperimentRunner runner, HomeConfig cfg, int repeats, String seriesId,
                                   Consumer<ExperimentResult> onRun) throws Exception {
        return run(runner, cfg, repeats, new RunProgress(seriesId, cfg.name()), onRun);
    }

    /**
     * Выполнить серию.
     *
     * @param progress ход серии: идентификатор серии, число завершённых повторений, отмена
     * @param onRun    вызывается после каждого повторения (для сохранения и вывода хода)
     */
    public static SeriesResult run(ExperimentRunner runner, HomeConfig cfg, int repeats, RunProgress progress,
                                   Consumer<ExperimentResult> onRun) throws Exception {
        if (repeats < 1) {
            throw new IllegalArgumentException("Число повторений должно быть положительным");
        }
        String seriesId = progress.runId;
        long t0 = System.currentTimeMillis();
        progress.repeats = repeats;
        progress.status = RunProgress.Status.RUNNING;
        SimulationConfig sim = cfg.simulation();
        List<Long> seeds = seeds(sim.seed(), repeats);
        List<ExperimentResult> runs = new ArrayList<>();
        for (int k = 0; k < repeats; k++) {
            HomeConfig c = cfg.withSimulation(new SimulationConfig(sim.evalDays(), seeds.get(k)));
            RunProgress p = new RunProgress(seriesId + "-s" + seeds.get(k), c.name());
            progress.current = p;
            progress.message = String.format("Повторение %d из %d (зерно %d)", k + 1, repeats, seeds.get(k));
            if (progress.isCancelled()) {
                throw new CancellationException("Серия остановлена пользователем");
            }
            ExperimentResult r = runner.run(c, p);
            progress.repeatsDone = k + 1;
            onRun.accept(r);
            // пошаговые ряды повторений серии не нужны, освобождаем память
            r.outdoor = null;
            r.truePreference = null;
            r.strategies.forEach(s -> s.trace = null);
            runs.add(r);
        }
        SeriesResult res = SeriesResult.build(seriesId, runs, seeds);
        res.durationSeconds = (System.currentTimeMillis() - t0) / 1000.0;
        progress.status = RunProgress.Status.DONE;
        progress.message = "Готово";
        return res;
    }
}
