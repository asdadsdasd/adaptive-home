package ru.vstu.adaptivehome.experiment;

import com.fasterxml.jackson.annotation.JsonIgnore;
import ru.vstu.adaptivehome.config.HomeConfig;

import java.util.ArrayList;
import java.util.List;

/** Итоги эксперимента: сравнение стратегий на одном и том же сценарии моделирования. */
public final class ExperimentResult {

    public String runId;
    public String presetName;
    public HomeConfig config;
    public String startedAt;
    public String finishedAt;
    public double durationSeconds;
    public int evalDays;
    public Integer eventDay;
    public String eventTitle;
    public List<String> zoneNames = new ArrayList<>();
    public List<DeviceInfo> devices = new ArrayList<>();
    public List<StrategyResult> strategies = new ArrayList<>();
    /** Автоматически сформированные выводы по результатам. */
    public List<String> conclusions = new ArrayList<>();

    /** Общие для всех стратегий пошаговые ряды: наружная температура и истинные предпочтения. */
    @JsonIgnore
    public transient float[] outdoor;
    @JsonIgnore
    public transient float[][] truePreference;

    public record DeviceInfo(String id, String name, String kind, int commands) {
    }

    public StrategyResult strategy(String id) {
        return strategies.stream().filter(s -> s.id.equals(id)).findFirst().orElse(null);
    }
}
