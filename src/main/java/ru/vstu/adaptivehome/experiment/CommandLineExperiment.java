package ru.vstu.adaptivehome.experiment;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.PresetService;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Запуск эксперимента из командной строки: {@code --cli=<пресет>} [{@code --days=N} {@code --seed=N}
 * {@code --strategies=A,B} {@code --export-trace} {@code --repeats=N}]. При {@code --repeats} больше 1
 * выполняется серия повторений с зёрнами seed…seed + N − 1 и проверка значимости различий.
 */
@Component
public class CommandLineExperiment implements ApplicationRunner {

    private final PresetService presets;
    private final ExperimentService experiments;
    private final ObjectMapper mapper;

    public CommandLineExperiment(PresetService presets, ExperimentService experiments, ObjectMapper mapper) {
        this.presets = presets;
        this.experiments = experiments;
        this.mapper = mapper;
    }

    @Override
    public void run(ApplicationArguments args) throws Exception {
        if (!args.containsOption("cli")) {
            return;
        }
        String target = args.getOptionValues("cli").getFirst();
        HomeConfig cfg;
        Path file = Path.of(target);
        if (Files.exists(file)) {
            cfg = mapper.readValue(file.toFile(), HomeConfig.class);
        } else {
            cfg = presets.find(target).map(PresetService.PresetEntry::config)
                    .orElseThrow(() -> new IllegalArgumentException("Пресет не найден: " + target));
        }
        var sim = cfg.simulation();
        int days = intOption(args, "days", sim.evalDays());
        long seed = intOption(args, "seed", (int) sim.seed());
        cfg = cfg.withSimulation(new ru.vstu.adaptivehome.config.SimulationConfig(days, seed));
        if (args.containsOption("strategies")) {
            cfg = new HomeConfig(cfg.id(), cfg.name(), cfg.description(), cfg.tags(), cfg.simulation(), cfg.climate(),
                    cfg.zones(), cfg.energy(), cfg.waterHeater(), cfg.occupants(), cfg.scenario(), cfg.lifeEvent(),
                    cfg.method(), List.of(args.getOptionValues("strategies").getFirst().split(",")));
        }

        int repeats = intOption(args, "repeats", 1);
        if (repeats > 1) {
            runSeries(cfg, repeats);
            return;
        }

        System.out.printf("Эксперимент «%s»: %d сут., зерно %d%n", cfg.name(), days, seed);
        long t0 = System.currentTimeMillis();
        ExperimentResult r = experiments.runNow(cfg);
        System.out.printf("Готово за %.1f с%n%n", (System.currentTimeMillis() - t0) / 1000.0);
        printTable(r);
        Path dir = Path.of("data", "reports");
        Files.createDirectories(dir);
        Path csv = dir.resolve(r.runId + ".csv");
        writeCsv(r, csv);
        System.out.println("\nТаблица сохранена: " + csv.toAbsolutePath());
        if (args.containsOption("export-trace")) {
            Path tr = dir.resolve(r.runId + "-trace.csv");
            writeTrace(r, tr);
            System.out.println("Пошаговые ряды: " + tr.toAbsolutePath());
        }
        System.out.println("Полные результаты: data/runs/" + r.runId + ".json");
    }

    private void runSeries(HomeConfig cfg, int repeats) throws Exception {
        var sim = cfg.simulation();
        System.out.printf("Серия «%s»: %d повторений по %d сут., зёрна %d…%d%n", cfg.name(), repeats,
                sim.evalDays(), sim.seed(), sim.seed() + repeats - 1);
        if (repeats < ExperimentSeries.MIN_REPEATS_FOR_WILCOXON) {
            System.out.printf("Внимание: при n < %d критерий Уилкоксона не может дать p < 0,05.%n",
                    ExperimentSeries.MIN_REPEATS_FOR_WILCOXON);
        }
        int[] done = {0};
        List<String> accuracy = new ArrayList<>();
        List<String> modes = new ArrayList<>();
        List<String> violations = new ArrayList<>();
        SeriesResult s = experiments.runSeriesNow(cfg, repeats, r -> {
            collectPreferences(r, accuracy, modes);
            r.strategies.forEach(x -> x.violationsByRule.forEach((rule, count) -> violations.add(String.join(";",
                    Long.toString(r.config.simulation().seed()), x.id, rule, Integer.toString(count)))));
            System.out.printf("  повторение %d/%d (зерно %d) готово%n", ++done[0], repeats,
                    r.config.simulation().seed());
        });
        System.out.printf("Готово за %.1f с%n%n", s.durationSeconds);
        printSeries(s);
        Path dir = Path.of("data", "reports");
        Files.createDirectories(dir);
        Path summary = dir.resolve(s.seriesId + "-summary.csv");
        Path tests = dir.resolve(s.seriesId + "-tests.csv");
        Path runs = dir.resolve(s.seriesId + "-runs.csv");
        writeSeriesSummary(s, summary);
        writeSeriesTests(s, tests);
        writeSeriesRuns(s, runs);
        writeLines(dir.resolve(s.seriesId + "-preference-daily.csv"),
                "Зерно;Стратегия;Сутки;Сумма |μ̂ − μ|, °C;Число шагов;Вмешательства в отопление", accuracy);
        writeLines(dir.resolve(s.seriesId + "-preference-modes.csv"),
                "Зерно;Стратегия;Зона;Режим;Оценка, °C;σ, °C;Истинное, °C", modes);
        writeLines(dir.resolve(s.seriesId + "-violations.csv"), "Зерно;Стратегия;Правило;Нарушений", violations);
        System.out.println("\nСводка: " + summary.toAbsolutePath());
        System.out.println("Критерии значимости: " + tests.toAbsolutePath());
        System.out.println("Значения по повторениям: " + runs.toAbsolutePath());
        System.out.println("Полные результаты: data/series/" + s.seriesId + ".json");
    }

    /** Точность модели предпочтений в одном повторении: ошибка по суткам и итоговые оценки по режимам. */
    private static void collectPreferences(ExperimentResult r, List<String> daily, List<String> modes) {
        String seed = Long.toString(r.config.simulation().seed());
        for (StrategyResult s : r.strategies) {
            for (int d = 0; d < s.dailyClimateInterventions.length; d++) {
                boolean has = s.dailyPreferenceErrorSum != null;
                daily.add(String.join(";", seed, s.id, Integer.toString(d + 1),
                        has ? n(s.dailyPreferenceErrorSum[d]) : "",
                        has ? Integer.toString(s.dailyPreferenceErrorCount[d]) : "",
                        n(s.dailyClimateInterventions[d])));
            }
            if (s.insights != null) {
                s.insights.preferences.forEach(p -> modes.add(String.join(";", seed, s.id, p.zone(), p.mode(),
                        n(p.estimate()), n(p.sigma()), n(p.truth()))));
            }
        }
    }

    private static void writeLines(Path path, String header, List<String> rows) throws Exception {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            w.print('\ufeff');
            w.println(header);
            rows.forEach(w::println);
        }
    }

    private static void printSeries(SeriesResult s) {
        System.out.printf("Среднее ± стандартное отклонение по %d повторениям%n", s.seeds.size());
        System.out.printf("%-34s %18s %14s %16s %16s %10s %12s%n", "Стратегия", "Затраты, руб.", "ΔE, %",
                "Диском./сут", "Вмеш./сут", "Наруш.", "τ_ad");
        for (SeriesResult.StrategySeries ss : s.strategies) {
            System.out.printf(Locale.ROOT, "%-34s %18s %14s %16s %16s %10s %12s%n", ss.title,
                    pm(ss, SeriesResult.Metric.COST, 1), pm(ss, SeriesResult.Metric.SAVING, 1),
                    pm(ss, SeriesResult.Metric.DISCOMFORT, 2), pm(ss, SeriesResult.Metric.INTERVENTIONS, 2),
                    pm(ss, SeriesResult.Metric.VIOLATIONS, 0), adaptation(ss));
        }
        if (s.comparisons.isEmpty()) {
            return;
        }
        System.out.printf("%nПредлагаемый метод против стратегий (разность «метод − стратегия», α = %.2f)%n", s.alpha);
        System.out.printf("%-34s %-18s %12s %9s %8s %10s %10s%n", "Стратегия", "Критерий", "Разность", "Δ, %",
                "Лучше", "p Уилк.", "p Стьюд.");
        for (SeriesResult.Comparison c : s.comparisons) {
            System.out.printf(Locale.ROOT, "%-34s %-18s %12.3f %9.1f %5d/%-2d %10.4f %10.4f%s%n", c.strategyTitle(),
                    c.metric().title, c.meanDiff(), c.relativeDiffPercent(), c.wins(), c.runs(), c.pWilcoxon(),
                    c.pStudent(), c.significant(s.alpha) ? " *" : "");
        }
        System.out.println("* — различие значимо по критерию Уилкоксона");
    }

    private static String pm(SeriesResult.StrategySeries ss, SeriesResult.Metric m, int digits) {
        SeriesResult.Summary x = ss.summary.get(m);
        return String.format(Locale.ROOT, "%." + digits + "f ± %." + digits + "f", x.mean(), x.sd());
    }

    /** Среднее время адаптации по повторениям и число повторений, в которых адаптация не завершилась. */
    private static String adaptation(SeriesResult.StrategySeries ss) {
        if (!ss.adaptationApplicable) {
            return "—";
        }
        double sum = 0;
        int ok = 0;
        for (Integer d : ss.adaptationDays) {
            if (d != null) {
                sum += d;
                ok++;
            }
        }
        int failed = ss.adaptationDays.size() - ok;
        String mean = ok == 0 ? "нет" : String.format(Locale.ROOT, "%.1f", sum / ok);
        return failed == 0 ? mean : mean + " (" + failed + " нет)";
    }

    private static void writeSeriesSummary(SeriesResult s, Path path) throws Exception {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            w.print('﻿');
            w.println("Стратегия;Критерий;Среднее;Стандартное отклонение;95 % ДИ, ±;Минимум;Максимум;Повторений");
            for (SeriesResult.StrategySeries ss : s.strategies) {
                ss.summary.forEach((m, x) -> w.println(String.join(";", ss.title, m.title, n(x.mean()), n(x.sd()),
                        n(x.ci95()), n(x.min()), n(x.max()), Integer.toString(s.seeds.size()))));
            }
        }
    }

    private static void writeSeriesTests(SeriesResult s, Path path) throws Exception {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            w.print('﻿');
            w.println("Стратегия;Критерий;Разность «метод − стратегия»;Разность, %;Метод лучше, повторений;"
                    + "Повторений;p (Уилкоксон);p (Стьюдент);Значимо при α = 0,05");
            for (SeriesResult.Comparison c : s.comparisons) {
                w.println(String.join(";", c.strategyTitle(), c.metric().title, n(c.meanDiff()),
                        n(c.relativeDiffPercent()), Integer.toString(c.wins()), Integer.toString(c.runs()),
                        p(c.pWilcoxon()), p(c.pStudent()), c.significant(s.alpha) ? "да" : "нет"));
            }
        }
    }

    private static void writeSeriesRuns(SeriesResult s, Path path) throws Exception {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            w.print('﻿');
            StringBuilder head = new StringBuilder("Зерно;Стратегия");
            for (SeriesResult.Metric m : SeriesResult.Metric.values()) {
                head.append(';').append(m.title);
            }
            w.println(head.append(";Время адаптации, сут"));
            for (int k = 0; k < s.seeds.size(); k++) {
                for (SeriesResult.StrategySeries ss : s.strategies) {
                    StringBuilder row = new StringBuilder().append(s.seeds.get(k)).append(';').append(ss.title);
                    for (SeriesResult.Metric m : SeriesResult.Metric.values()) {
                        row.append(';').append(n(ss.values.get(m)[k]));
                    }
                    Integer d = ss.adaptationDays.get(k);
                    w.println(row.append(';').append(d == null ? "" : d.toString()));
                }
            }
        }
    }

    private static String p(double v) {
        return String.format(Locale.ROOT, "%.5f", v).replace('.', ',');
    }

    private static int intOption(ApplicationArguments args, String name, int def) {
        return args.containsOption(name) ? Integer.parseInt(args.getOptionValues(name).getFirst()) : def;
    }

    private static void printTable(ExperimentResult r) {
        System.out.printf("%-34s %10s %8s %10s %9s %7s %8s %8s%n", "Стратегия", "Затраты", "ΔE, %",
                "Диском./сут", "Вмеш./сут", "Наруш.", "τ_ad", "мс/шаг");
        for (StrategyResult s : r.strategies) {
            System.out.printf(Locale.ROOT, "%-34s %10.1f %8.1f %10.2f %9.2f %7d %8s %8.2f%n", s.title, s.cost,
                    s.savingPercent, s.discomfortPerDay, s.interventionsPerDay, s.violations,
                    s.adaptationApplicable ? (s.adaptationDays == null ? "нет" : s.adaptationDays.toString()) : "—",
                    s.msPerStep);
        }
        System.out.println();
        for (StrategyResult s : r.strategies) {
            System.out.printf(Locale.ROOT, "%-34s электро %.0f кВт·ч, тепло %.0f кВт·ч, пик %.1f кВт, вмешательства %s%n",
                    s.title, s.electricKwh, s.heatKwh, s.peakPowerKw, s.interventionsByDevice);
        }
        System.out.println();
        r.conclusions.forEach(c -> System.out.println("• " + c));
    }

    private static void writeCsv(ExperimentResult r, Path path) throws Exception {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            w.print('﻿');
            w.println("Стратегия;Затраты, руб.;Экономия, %;Электроэнергия, кВт·ч;Тепло, кВт·ч;"
                    + "Дискомфорт темп., °C·ч/сут;Дискомфорт свет, 100 лк·ч/сут;Дискомфорт сводный/сут;"
                    + "Вмешательства/сут;Нарушения;Время адаптации, сут;мс/шаг");
            for (StrategyResult s : r.strategies) {
                w.println(String.join(";", s.title, n(s.cost), n(s.savingPercent), n(s.electricKwh), n(s.heatKwh),
                        n(s.discomfortTempPerDay), n(s.discomfortLightPerDay), n(s.discomfortPerDay),
                        n(s.interventionsPerDay), Integer.toString(s.violations),
                        s.adaptationDays == null ? "" : s.adaptationDays.toString(), n(s.msPerStep)));
            }
        }
    }

    /** Пошаговые ряды тестового интервала: температура, уставка, присутствие и истинное предпочтение по зонам. */
    private static void writeTrace(ExperimentResult r, Path path) throws Exception {
        try (PrintWriter w = new PrintWriter(Files.newBufferedWriter(path, StandardCharsets.UTF_8))) {
            StringBuilder head = new StringBuilder("step;day;hour;outdoor");
            for (int z = 0; z < r.zoneNames.size(); z++) {
                head.append(";pref_").append(z);
            }
            for (StrategyResult s : r.strategies) {
                for (int z = 0; z < r.zoneNames.size(); z++) {
                    head.append(';').append(s.id).append("_T").append(z)
                            .append(';').append(s.id).append("_sp").append(z)
                            .append(';').append(s.id).append("_occ").append(z);
                }
                head.append(';').append(s.id).append("_cost;").append(s.id).append("_int");
            }
            w.println(head);
            int n = r.outdoor.length;
            for (int i = 0; i < n; i++) {
                StringBuilder row = new StringBuilder();
                row.append(i).append(';').append(i / 288).append(';')
                        .append(String.format(Locale.ROOT, "%.3f", (i % 288) / 12.0)).append(';')
                        .append(r.outdoor[i]);
                for (float[] pref : r.truePreference) {
                    row.append(';').append(pref[i]);
                }
                for (StrategyResult s : r.strategies) {
                    for (int z = 0; z < r.zoneNames.size(); z++) {
                        row.append(';').append(s.trace.temp[z][i]).append(';').append(s.trace.setpoint[z][i])
                                .append(';').append(s.trace.occupied[z][i]);
                    }
                    row.append(';').append(s.trace.cost[i]).append(';').append(s.trace.interventions[i]);
                }
                w.println(row);
            }
        }
    }

    private static String n(double v) {
        return String.format(Locale.ROOT, "%.3f", v).replace('.', ',');
    }
}
