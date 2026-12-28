package ru.vstu.adaptivehome.experiment;

import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.LifeEventConfig;
import ru.vstu.adaptivehome.control.Controller;
import ru.vstu.adaptivehome.control.AdaptiveController;
import ru.vstu.adaptivehome.control.Rule;
import ru.vstu.adaptivehome.control.ScenarioController;
import ru.vstu.adaptivehome.control.Shield;
import ru.vstu.adaptivehome.model.DeviceKind;
import ru.vstu.adaptivehome.model.DeviceSpec;
import ru.vstu.adaptivehome.model.HomeLayout;
import ru.vstu.adaptivehome.model.ManualEvent;
import ru.vstu.adaptivehome.model.Observation;
import ru.vstu.adaptivehome.model.Period;
import ru.vstu.adaptivehome.sim.HomeSimulator;
import ru.vstu.adaptivehome.sim.StepOutcome;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;

/**
 * Проведение вычислительного эксперимента: все стратегии работают на интервале моделирования
 * в одинаковых внешних условиях (одно зерно генератора), после чего вычисляются критерии качества
 * раздела 2.1.3. Адаптивные стратегии начинают работу без предварительного обучения.
 */
public final class ExperimentRunner {

    private final int parallelism;

    public ExperimentRunner(int parallelism) {
        this.parallelism = Math.max(1, parallelism);
    }

    public ExperimentResult run(HomeConfig cfg, RunProgress progress) throws Exception {
        long t0 = System.currentTimeMillis();
        progress.startedAtMillis = t0;
        progress.status = RunProgress.Status.RUNNING;
        List<Strategy> strategies = orderedStrategies(cfg);
        for (Strategy s : strategies) {
            RunProgress.StrategyProgress p = new RunProgress.StrategyProgress();
            p.title = s.title();
            progress.strategies.put(s.name(), p);
        }

        HomeLayout layout = new HomeLayout(cfg);
        ExperimentResult result = new ExperimentResult();
        result.runId = progress.runId;
        result.presetName = cfg.name();
        result.config = cfg;
        result.startedAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        result.evalDays = cfg.simulation().evalDays();
        LifeEventConfig ev = cfg.lifeEvent();
        result.eventDay = ev.isNone() ? null : ev.day();
        result.eventTitle = eventTitle(ev);
        layout.zones.forEach(z -> result.zoneNames.add(z.name()));
        for (DeviceSpec d : layout.devices) {
            result.devices.add(new ExperimentResult.DeviceInfo(d.id(), d.name(), d.kind().name(), d.size()));
        }
        fillCommonSeries(cfg, layout, result);

        progress.message = "Моделирование";
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(parallelism, strategies.size()));
        try {
            List<Future<StrategyResult>> futures = new ArrayList<>();
            for (Strategy s : strategies) {
                futures.add(pool.submit(() -> runStrategy(cfg, s, progress)));
            }
            for (Future<StrategyResult> f : futures) {
                result.strategies.add(f.get());
            }
        } finally {
            pool.shutdownNow();
        }

        StrategyResult base = result.strategy(Strategy.SCENARIO.name());
        for (StrategyResult r : result.strategies) {
            r.savingPercent = base == null || base.cost <= 0 ? 0 : (base.cost - r.cost) / base.cost * 100;
        }
        result.conclusions.addAll(Conclusions.build(result));
        result.finishedAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        result.durationSeconds = (System.currentTimeMillis() - t0) / 1000.0;
        progress.status = RunProgress.Status.DONE;
        progress.message = "Готово";
        return result;
    }

    /** Сценарное управление выполняется всегда: оно задаёт базовый уровень E_base. */
    private static List<Strategy> orderedStrategies(HomeConfig cfg) {
        LinkedHashSet<Strategy> set = new LinkedHashSet<>();
        set.add(Strategy.SCENARIO);
        for (String s : cfg.strategies()) {
            set.add(Strategy.parse(s));
        }
        List<Strategy> list = new ArrayList<>(set);
        list.sort(Comparator.comparingInt(Enum::ordinal));
        return list;
    }

    public static String eventTitle(LifeEventConfig ev) {
        return switch (ev.type()) {
            case "REMOTE_WORK" -> "Переход на удалённую работу";
            case "PREFERENCE_SHIFT" -> String.format("Изменение предпочтений на %+.1f °C", ev.magnitude())
                    + (ev.periods() == null || ev.periods().isEmpty() ? "" : " (" + ev.periods().stream()
                    .map(Period::title).collect(Collectors.joining(", ")) + ")");
            case "VACATION" -> "Отъезд в отпуск";
            case "LATE_SCHEDULE" -> String.format("Сдвиг распорядка на %.1f ч", ev.magnitude());
            default -> "Без смены режима";
        };
    }

    private static void fillCommonSeries(HomeConfig cfg, HomeLayout layout, ExperimentResult result) {
        int n = cfg.simulation().evalDays() * Observation.STEPS_PER_DAY;
        HomeSimulator sim = new HomeSimulator(cfg, layout, cfg.simulation().seed());
        result.outdoor = new float[n];
        result.truePreference = new float[layout.zoneCount()][n];
        // погода не зависит от управления, поэтому её можно получить прогоном любой стратегии
        ScenarioController sc = new ScenarioController(layout);
        for (int i = 0; i < n; i++) {
            Observation o = sim.observe();
            result.outdoor[i] = (float) o.outdoorTemp;
            for (int z = 0; z < layout.zoneCount(); z++) {
                result.truePreference[z][i] = (float) sim.truePreference(z, o.hour, o.day);
            }
            sim.step(sc.decide(o));
        }
    }

    private StrategyResult runStrategy(HomeConfig cfg, Strategy strategy, RunProgress progress) {
        RunProgress.StrategyProgress p = progress.strategies.get(strategy.name());
        HomeLayout layout = new HomeLayout(cfg);
        long seed = cfg.simulation().seed();
        int evalDays = cfg.simulation().evalDays();
        p.days = evalDays;

        StrategyResult r = new StrategyResult();
        r.id = strategy.name();
        r.title = strategy.title();
        r.description = strategy.description();
        r.adaptive = strategy.adaptive();
        r.ablation = strategy.ablation();

        try (Controller c = strategy.create(layout, cfg.method())) {
            p.phase = "моделирование";
            evaluate(cfg, layout, c, r, p, progress);
            if (c instanceof AdaptiveController ac) {
                HomeSimulator ref = new HomeSimulator(cfg, layout, seed);
                int lastDay = evalDays - 1;
                ac.fillPreferenceTable((z, mode) -> {
                    double hour = switch (mode / 2) {
                        case 0 -> 8.0;
                        case 1 -> 13.0;
                        case 2 -> 20.0;
                        default -> 2.0;
                    };
                    int day = lastDay;
                    boolean workday = mode % 2 == 0;
                    while (day > 0 && (day % 7 < 5) != workday) {
                        day--;
                    }
                    return ref.truePreference(z, hour, Math.max(day, 0));
                }, evalDays * 24.0);
                ac.fillThermalTable();
            }
            r.insights = c.insights();
            p.phase = "готово";
            p.percent = 100;
        }
        return r;
    }

    private void evaluate(HomeConfig cfg, HomeLayout layout, Controller c, StrategyResult r,
                          RunProgress.StrategyProgress p, RunProgress progress) {
        int days = cfg.simulation().evalDays();
        int n = days * Observation.STEPS_PER_DAY;
        HomeSimulator sim = new HomeSimulator(cfg, layout, cfg.simulation().seed());
        Shield rules = new Shield(layout);
        Map<Rule, Integer> byRule = Shield.emptyCounts();
        StrategyResult.Trace trace = new StrategyResult.Trace(layout.zoneCount(), n);
        r.dailyCost = new double[days];
        r.dailyDiscomfort = new double[days];
        r.dailyInterventions = new double[days];
        r.dailyClimateInterventions = new double[days];
        r.dailyViolations = new double[days];
        AdaptiveController learner = c instanceof AdaptiveController ac
                && !Double.isNaN(ac.preferenceEstimate(0, 0, true)) ? ac : null;
        if (learner != null) {
            r.dailyPreferenceErrorSum = new double[days];
            r.dailyPreferenceErrorCount = new int[days];
        }
        double dTemp = 0;
        double dLight = 0;
        double dWater = 0;
        long decideNanos = 0;

        for (int i = 0; i < n; i++) {
            int day = i / Observation.STEPS_PER_DAY;
            Observation obs = sim.observe();
            for (ManualEvent me : obs.manualEvents) {
                DeviceKind kind = layout.devices.get(me.device()).kind();
                r.interventionsByDevice.merge(kind.title(), 1, Integer::sum);
                if (kind == DeviceKind.RADIATOR || kind == DeviceKind.AIR_CONDITIONER) {
                    // событие видно в начале следующего шага; относим его к суткам, в которые оно произошло
                    int eventDay = (int) (me.step() / Observation.STEPS_PER_DAY);
                    r.dailyClimateInterventions[Math.min(eventDay, days - 1)]++;
                }
            }
            long t = System.nanoTime();
            int[] a = c.decide(obs);
            decideNanos += System.nanoTime() - t;
            if (learner != null) {
                for (int z = 0; z < layout.zoneCount(); z++) {
                    double est = learner.preferenceEstimate(z, obs.hour, obs.workday);
                    if (obs.occupied[z] && !Double.isNaN(est)) {
                        r.dailyPreferenceErrorSum[day] += Math.abs(est - sim.truePreference(z, obs.hour, obs.day));
                        r.dailyPreferenceErrorCount[day]++;
                    }
                }
            }
            List<Shield.Violation> v = rules.check(obs, a);
            for (Shield.Violation x : v) {
                byRule.merge(x.rule(), 1, Integer::sum);
            }
            r.violations += v.size();
            r.dailyViolations[day] += v.size();

            for (int z = 0; z < layout.zoneCount(); z++) {
                int dev = layout.radiator[z] >= 0 ? layout.radiator[z] : layout.airConditioner[z];
                float sp = Float.NaN;
                if (dev >= 0) {
                    int cmd = obs.hold[dev] ? obs.commands[dev] : a[dev];
                    DeviceSpec d = layout.devices.get(dev);
                    if (d.kind() != DeviceKind.AIR_CONDITIONER || cmd > 0) {
                        sp = (float) d.values()[cmd];
                    }
                }
                trace.setpoint[z][i] = sp;
            }

            StepOutcome out = sim.step(a);
            r.cost += out.cost();
            r.electricKwh += out.electricKwh();
            r.heatKwh += out.heatKwh();
            dTemp += out.discomfortTemp();
            dLight += out.discomfortLight();
            dWater += out.discomfortWater();
            r.interventionsTotal += out.interventions();
            r.peakPowerKw = Math.max(r.peakPowerKw, out.powerKw());
            r.dailyCost[day] += out.cost();
            r.dailyDiscomfort[day] += out.discomfortTotal();
            r.dailyInterventions[day] += out.interventions();

            for (int z = 0; z < layout.zoneCount(); z++) {
                trace.temp[z][i] = (float) out.zoneTemp()[z];
                trace.occupied[z][i] = (byte) (out.occupied()[z] ? 1 : 0);
            }
            trace.power[i] = (float) out.powerKw();
            trace.cost[i] = (float) out.cost();
            trace.interventions[i] = (short) out.interventions();

            if ((i + 1) % Observation.STEPS_PER_DAY == 0) {
                c.endOfDay(day);
                p.day = day + 1;
                p.percent = 100.0 * (day + 1) / days;
                checkCancelled(progress);
            }
        }
        r.discomfortTempPerDay = dTemp / days;
        r.discomfortLightPerDay = dLight / days;
        r.discomfortWaterPerDay = dWater / days;
        r.discomfortPerDay = (dTemp + 0.5 * dLight + 0.1 * dWater) / days;
        r.interventionsPerDay = (double) r.interventionsTotal / days;
        r.msPerStep = decideNanos / 1e6 / n;
        byRule.forEach((rule, count) -> {
            if (count > 0) {
                r.violationsByRule.put(rule.title(), count);
            }
        });
        computeAdaptation(cfg, r);
        r.trace = trace;
    }

    /**
     * Время адаптации τ_ad: число суток после смены режима, за которое скользящее (3 сут) среднее числа
     * вмешательств в работу отопления и кондиционирования возвращается к уровню недели, предшествовавшей смене
     * (с допуском 20 % или 0,5 вмешательства).
     */
    static void computeAdaptation(HomeConfig cfg, StrategyResult r) {
        LifeEventConfig ev = cfg.lifeEvent();
        double[] daily = r.dailyClimateInterventions;
        int days = daily.length;
        if (ev.isNone() || "VACATION".equals(ev.type()) || ev.day() < 3 || ev.day() >= days - 3) {
            r.adaptationApplicable = false;
            return;
        }
        r.adaptationApplicable = true;
        int from = Math.max(0, ev.day() - 7);
        double before = 0;
        for (int d = from; d < ev.day(); d++) {
            before += daily[d];
        }
        before /= ev.day() - from;
        double after = 0;
        for (int d = ev.day(); d < days; d++) {
            after += daily[d];
        }
        r.interventionsBeforeEvent = before;
        r.interventionsAfterEvent = after / (days - ev.day());
        double level = Math.max(before * 1.2, before + 0.5);
        for (int d = ev.day() + 2; d < days; d++) {
            double avg = (daily[d] + daily[d - 1] + daily[d - 2]) / 3;
            if (avg <= level) {
                r.adaptationDays = d - ev.day() - 1;
                return;
            }
        }
        r.adaptationDays = null;
    }

    private static void checkCancelled(RunProgress progress) {
        if (progress.isCancelled()) {
            throw new CancellationException("Эксперимент остановлен пользователем");
        }
    }

    /** Подпись режима для таблицы предпочтений (используется интерфейсом). */
    public static String modeTitle(int mode) {
        return Period.modeTitle(mode);
    }
}
