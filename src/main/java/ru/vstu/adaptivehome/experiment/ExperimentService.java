package ru.vstu.adaptivehome.experiment;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import ru.vstu.adaptivehome.config.HomeConfig;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Очередь экспериментов: запуск в фоне, отслеживание хода, хранение результатов в памяти и на диске.
 */
@Service
public class ExperimentService {

    private static final Logger log = LoggerFactory.getLogger(ExperimentService.class);
    private static final int KEEP_IN_MEMORY = 6;

    private final ObjectMapper mapper;
    private final Path runsDir;
    private final ExperimentRunner runner;
    private final ExecutorService queue = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "experiments");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, RunProgress> progress = new LinkedHashMap<>();
    private final Map<String, ExperimentResult> results = new LinkedHashMap<>();
    private final Map<String, SeriesResult> seriesResults = new LinkedHashMap<>();

    public ExperimentService(ObjectMapper mapper,
                             @Value("${adaptive-home.runs-dir:data/runs}") String runsDir,
                             @Value("${adaptive-home.parallelism:0}") int parallelism) {
        this.mapper = mapper;
        this.runsDir = Path.of(runsDir);
        int cores = Runtime.getRuntime().availableProcessors();
        this.runner = new ExperimentRunner(parallelism > 0 ? parallelism : Math.max(1, cores / 2));
    }

    public synchronized RunProgress start(HomeConfig cfg) {
        List<String> errors = cfg.validate();
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", errors));
        }
        String id = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                + "-" + Integer.toString((int) (Math.random() * 1296), 36);
        RunProgress p = new RunProgress(id, cfg.name());
        progress.put(id, p);
        queue.submit(() -> execute(cfg, p));
        return p;
    }

    private void execute(HomeConfig cfg, RunProgress p) {
        try {
            ExperimentResult r = runner.run(cfg, p);
            synchronized (this) {
                results.put(p.runId, r);
                trimMemory();
            }
            persist(r);
        } catch (CancellationException e) {
            p.status = RunProgress.Status.CANCELLED;
            p.message = "Остановлено";
        } catch (ExecutionException e) {
            fail(p, e.getCause() instanceof CancellationException ? null : e.getCause());
        } catch (Exception e) {
            fail(p, e);
        }
    }

    private void fail(RunProgress p, Throwable e) {
        if (e == null) {
            p.status = RunProgress.Status.CANCELLED;
            p.message = "Остановлено";
            return;
        }
        log.error("Эксперимент {} завершился с ошибкой", p.runId, e);
        p.status = RunProgress.Status.FAILED;
        p.message = "Ошибка: " + e.getMessage();
    }

    private void trimMemory() {
        while (results.size() > KEEP_IN_MEMORY) {
            String oldest = results.keySet().iterator().next();
            results.remove(oldest);
        }
    }

    private void persist(ExperimentResult r) {
        try {
            Files.createDirectories(runsDir);
            mapper.writerWithDefaultPrettyPrinter().writeValue(runsDir.resolve(r.runId + ".json").toFile(), r);
        } catch (IOException e) {
            log.warn("Не удалось сохранить результаты {}", r.runId, e);
        }
    }

    public synchronized Optional<RunProgress> progress(String id) {
        return Optional.ofNullable(progress.get(id));
    }

    public synchronized List<RunProgress> active() {
        List<RunProgress> list = new ArrayList<>();
        for (RunProgress p : progress.values()) {
            if (p.status == RunProgress.Status.RUNNING || p.status == RunProgress.Status.QUEUED) {
                list.add(p);
            }
        }
        return list;
    }

    public boolean cancel(String id) {
        RunProgress p = progress(id).orElse(null);
        if (p == null) {
            return false;
        }
        p.cancel();
        return true;
    }

    /** Результат из памяти (с пошаговыми рядами) или с диска (только сводка). */
    public Optional<ExperimentResult> result(String id) {
        synchronized (this) {
            ExperimentResult r = results.get(id);
            if (r != null) {
                return Optional.of(r);
            }
        }
        if (!id.matches("[a-zA-Z0-9\\-]+")) {
            return Optional.empty();
        }
        Path file = runsDir.resolve(id + ".json");
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(mapper.readValue(file.toFile(), ExperimentResult.class));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public record RunSummary(String runId, String presetName, String finishedAt, double durationSeconds,
                             int strategies, Double proposedSaving, Double proposedInterventions) {
    }

    public List<RunSummary> history() {
        List<RunSummary> out = new ArrayList<>();
        if (!Files.isDirectory(runsDir)) {
            return out;
        }
        try (Stream<Path> files = Files.list(runsDir)) {
            files.filter(p -> p.toString().endsWith(".json"))
                    .sorted(Comparator.reverseOrder())
                    .limit(50)
                    .forEach(p -> {
                        try {
                            ExperimentResult r = mapper.readValue(p.toFile(), ExperimentResult.class);
                            StrategyResult pr = r.strategy(Strategy.PROPOSED.name());
                            out.add(new RunSummary(r.runId, r.presetName, r.finishedAt, r.durationSeconds,
                                    r.strategies.size(), pr == null ? null : pr.savingPercent,
                                    pr == null ? null : pr.interventionsPerDay));
                        } catch (IOException e) {
                            // пропускаем повреждённые файлы
                        }
                    });
        } catch (IOException e) {
            log.warn("Не удалось прочитать историю", e);
        }
        return out;
    }

    /** Синхронный запуск (для командной строки). */
    public ExperimentResult runNow(HomeConfig cfg) throws Exception {
        RunProgress p = new RunProgress("cli-" + System.currentTimeMillis(), cfg.name());
        ExperimentResult r = runner.run(cfg, p);
        persist(r);
        return r;
    }

    /** Синхронный запуск серии повторений с разными зёрнами; каждое повторение сохраняется отдельно. */
    public SeriesResult runSeriesNow(HomeConfig cfg, int repeats, Consumer<ExperimentResult> onRun) throws Exception {
        String id = "series-" + System.currentTimeMillis();
        SeriesResult s = ExperimentSeries.run(runner, cfg, repeats, new RunProgress(id, cfg.name()), r -> {
            persist(r);
            onRun.accept(r);
        });
        persistSeries(s);
        return s;
    }

    /** Поставить серию повторений в очередь; ход отслеживается так же, как у одиночного эксперимента. */
    public synchronized RunProgress startSeries(HomeConfig cfg, int repeats) {
        List<String> errors = cfg.validate();
        if (!errors.isEmpty()) {
            throw new IllegalArgumentException(String.join("; ", errors));
        }
        if (repeats < 2 || repeats > 100) {
            throw new IllegalArgumentException("Число повторений серии должно быть от 2 до 100");
        }
        String id = "series-" + System.currentTimeMillis();
        RunProgress p = new RunProgress(id, cfg.name());
        p.repeats = repeats;
        progress.put(id, p);
        queue.submit(() -> {
            try {
                SeriesResult s = ExperimentSeries.run(runner, cfg, repeats, p, this::persist);
                synchronized (this) {
                    seriesResults.put(id, s);
                }
                persistSeries(s);
            } catch (CancellationException e) {
                p.status = RunProgress.Status.CANCELLED;
                p.message = "Остановлено";
            } catch (ExecutionException e) {
                fail(p, e.getCause() instanceof CancellationException ? null : e.getCause());
            } catch (Exception e) {
                fail(p, e);
            }
        });
        return p;
    }

    private Path seriesDir() {
        return runsDir.resolveSibling("series");
    }

    private void persistSeries(SeriesResult s) {
        try {
            Files.createDirectories(seriesDir());
            mapper.writerWithDefaultPrettyPrinter().writeValue(seriesDir().resolve(s.seriesId + ".json").toFile(), s);
        } catch (IOException e) {
            log.warn("Не удалось сохранить результаты серии {}", s.seriesId, e);
        }
    }

    public Optional<SeriesResult> seriesResult(String id) {
        synchronized (this) {
            SeriesResult s = seriesResults.get(id);
            if (s != null) {
                return Optional.of(s);
            }
        }
        if (!id.matches("[a-zA-Z0-9\\-]+")) {
            return Optional.empty();
        }
        Path file = seriesDir().resolve(id + ".json");
        if (!Files.exists(file)) {
            return Optional.empty();
        }
        try {
            return Optional.of(mapper.readValue(file.toFile(), SeriesResult.class));
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    public record SeriesSummary(String seriesId, String presetName, int repeats, int evalDays,
                                double durationSeconds) {
    }

    public List<SeriesSummary> seriesHistory() {
        List<SeriesSummary> out = new ArrayList<>();
        if (!Files.isDirectory(seriesDir())) {
            return out;
        }
        try (Stream<Path> files = Files.list(seriesDir())) {
            files.filter(p -> p.toString().endsWith(".json"))
                    .sorted(Comparator.reverseOrder())
                    .limit(50)
                    .forEach(p -> {
                        try {
                            SeriesResult s = mapper.readValue(p.toFile(), SeriesResult.class);
                            out.add(new SeriesSummary(s.seriesId, s.presetName, s.seeds.size(), s.evalDays,
                                    s.durationSeconds));
                        } catch (IOException e) {
                            // пропускаем повреждённые файлы
                        }
                    });
        } catch (IOException e) {
            log.warn("Не удалось прочитать историю серий", e);
        }
        return out;
    }

    public RunProgress newProgressForCli(HomeConfig cfg) {
        return new RunProgress("cli", cfg.name());
    }

    public ExperimentRunner runner() {
        return runner;
    }

    @PreDestroy
    void shutdown() {
        synchronized (this) {
            progress.values().forEach(RunProgress::cancel);
        }
        queue.shutdownNow();
    }
}
