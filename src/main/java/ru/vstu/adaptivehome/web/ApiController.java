package ru.vstu.adaptivehome.web;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.PresetService;
import ru.vstu.adaptivehome.config.SimulationConfig;
import ru.vstu.adaptivehome.config.ZoneConfig;
import ru.vstu.adaptivehome.experiment.ExperimentResult;
import ru.vstu.adaptivehome.experiment.ExperimentRunner;
import ru.vstu.adaptivehome.experiment.ExperimentService;
import ru.vstu.adaptivehome.experiment.RunProgress;
import ru.vstu.adaptivehome.experiment.SeriesResult;
import ru.vstu.adaptivehome.experiment.Strategy;
import ru.vstu.adaptivehome.experiment.StrategyResult;
import ru.vstu.adaptivehome.model.Observation;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Программный интерфейс веб-страницы: пресеты, запуск экспериментов и серий, ход выполнения, результаты. */
@RestController
@RequestMapping("/api")
public class ApiController {

    private static final int MAX_DAYS = 365;

    private final PresetService presets;
    private final ExperimentService experiments;

    public ApiController(PresetService presets, ExperimentService experiments) {
        this.presets = presets;
        this.experiments = experiments;
    }

    public record PresetView(String id, String name, String description, List<String> tags, boolean builtIn,
                             int evalDays, long seed, List<String> strategies, String event, List<String> zones) {
    }

    @GetMapping("/presets")
    public List<PresetView> presets() {
        return presets.list().stream().map(e -> {
            HomeConfig c = e.config();
            return new PresetView(c.id(), c.name(), c.description(), c.tags(), e.builtIn(),
                    c.simulation().evalDays(), c.simulation().seed(), c.strategies(),
                    ExperimentRunner.eventTitle(c.lifeEvent()), c.zones().stream().map(ZoneConfig::name).toList());
        }).toList();
    }

    public record StrategyView(String id, String title, String description, boolean adaptive, boolean ablation) {
    }

    @GetMapping("/strategies")
    public List<StrategyView> strategies() {
        return Arrays.stream(Strategy.values())
                .map(s -> new StrategyView(s.name(), s.title(), s.description(), s.adaptive(), s.ablation()))
                .toList();
    }

    /** Запрос на запуск: при repeats больше 1 выполняется серия повторений со статистикой. */
    public record RunRequest(String presetId, Integer days, Long seed, List<String> strategies, Integer repeats) {
    }

    public record Started(String id, boolean series) {
    }

    @PostMapping("/runs")
    public Started start(@RequestBody RunRequest req) {
        HomeConfig cfg = presets.find(req.presetId())
                .map(PresetService.PresetEntry::config)
                .orElseThrow(() -> new IllegalArgumentException("Пресет не найден: " + req.presetId()));
        int days = req.days() == null ? cfg.simulation().evalDays() : req.days();
        if (days < 1 || days > MAX_DAYS) {
            throw new IllegalArgumentException("Длительность моделирования должна быть от 1 до " + MAX_DAYS + " сут.");
        }
        long seed = req.seed() == null ? cfg.simulation().seed() : req.seed();
        cfg = cfg.withSimulation(new SimulationConfig(days, seed));
        if (req.strategies() != null && !req.strategies().isEmpty()) {
            List<String> ids = new ArrayList<>();
            for (String s : req.strategies()) {
                try {
                    ids.add(Strategy.parse(s).name());
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException("Неизвестная стратегия: " + s);
                }
            }
            cfg = cfg.withStrategies(ids);
        }
        int repeats = req.repeats() == null ? 1 : req.repeats();
        RunProgress p = repeats > 1 ? experiments.startSeries(cfg, repeats) : experiments.start(cfg);
        return new Started(p.runId, p.series());
    }

    public record StrategyProgressView(String title, String phase, double percent, int day, int days) {
    }

    public record ProgressView(String id, String presetName, RunProgress.Status status, String message,
                               double percent, boolean series, int repeats, int repeatsDone,
                               List<StrategyProgressView> strategies) {
    }

    @GetMapping("/progress/{id}")
    public ProgressView progress(@PathVariable String id) {
        RunProgress p = experiments.progress(id).orElseThrow(() -> notFound("Эксперимент не найден"));
        RunProgress shown = p.series() && p.current != null ? p.current : p;
        List<StrategyProgressView> list = shown.strategies.values().stream()
                .map(s -> new StrategyProgressView(s.title, s.phase, s.percent, s.day, s.days)).toList();
        return new ProgressView(p.runId, p.presetName, p.status, p.message, p.percent(), p.series(), p.repeats,
                p.repeatsDone, list);
    }

    @PostMapping("/progress/{id}/cancel")
    public Map<String, Boolean> cancel(@PathVariable String id) {
        return Map.of("cancelled", experiments.cancel(id));
    }

    @GetMapping("/runs")
    public List<ExperimentService.RunSummary> history() {
        return experiments.history();
    }

    @GetMapping("/runs/{id}")
    public ExperimentResult result(@PathVariable String id) {
        return experiments.result(id).orElseThrow(() -> notFound("Результаты не найдены"));
    }

    public record TraceStrategy(String id, String title, float[] temp, float[] setpoint, float[] power) {
    }

    public record TraceView(int zone, String zoneName, int fromDay, int days, float[] hours, float[] outdoor,
                            float[] preference, int[] occupied, List<TraceStrategy> strategies) {
    }

    /** Пошаговые ряды одной зоны за несколько суток (доступны, пока результат хранится в памяти). */
    @GetMapping("/runs/{id}/trace")
    public TraceView trace(@PathVariable String id, @RequestParam(defaultValue = "0") int zone,
                           @RequestParam(defaultValue = "0") int from, @RequestParam(defaultValue = "3") int days) {
        ExperimentResult r = experiments.result(id).orElseThrow(() -> notFound("Результаты не найдены"));
        if (r.outdoor == null || r.strategies.isEmpty() || r.strategies.getFirst().trace == null) {
            throw notFound("Пошаговые ряды есть только у экспериментов текущего сеанса работы программы");
        }
        if (zone < 0 || zone >= r.zoneNames.size()) {
            throw new IllegalArgumentException("Нет зоны с номером " + zone);
        }
        int perDay = Observation.STEPS_PER_DAY;
        int fromDay = Math.max(0, Math.min(from, r.evalDays - 1));
        int nDays = Math.max(1, Math.min(days, r.evalDays - fromDay));
        int a = fromDay * perDay;
        int n = nDays * perDay;
        float[] hours = new float[n];
        for (int i = 0; i < n; i++) {
            hours[i] = (float) ((a + i) * Observation.STEP_HOURS);
        }
        // присутствие берётся из трассы сценарного управления: распорядок не зависит от стратегии
        byte[] occupied = r.strategies.getFirst().trace.occupied[zone];
        int[] occ = new int[n];
        for (int i = 0; i < n; i++) {
            occ[i] = occupied[a + i];
        }
        List<TraceStrategy> list = new ArrayList<>();
        for (StrategyResult s : r.strategies) {
            list.add(new TraceStrategy(s.id, s.title, Arrays.copyOfRange(s.trace.temp[zone], a, a + n),
                    Arrays.copyOfRange(s.trace.setpoint[zone], a, a + n),
                    Arrays.copyOfRange(s.trace.power, a, a + n)));
        }
        return new TraceView(zone, r.zoneNames.get(zone), fromDay, nDays, hours,
                Arrays.copyOfRange(r.outdoor, a, a + n), Arrays.copyOfRange(r.truePreference[zone], a, a + n),
                occ, list);
    }

    @GetMapping("/series")
    public List<ExperimentService.SeriesSummary> seriesHistory() {
        return experiments.seriesHistory();
    }

    @GetMapping("/series/{id}")
    public SeriesResult series(@PathVariable String id) {
        return experiments.seriesResult(id).orElseThrow(() -> notFound("Результаты серии не найдены"));
    }

    private static ResponseStatusException notFound(String message) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, message);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> status(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode()).body(Map.of("error", String.valueOf(e.getReason())));
    }
}
