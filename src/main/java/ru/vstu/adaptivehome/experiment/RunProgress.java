package ru.vstu.adaptivehome.experiment;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/** Ход выполнения эксперимента для отображения в интерфейсе. */
public final class RunProgress {

    public enum Status { QUEUED, RUNNING, DONE, FAILED, CANCELLED }

    public static final class StrategyProgress {
        public volatile String title;
        public volatile String phase = "ожидание";
        public volatile double percent;
        public volatile int day;
        public volatile int days;
    }

    public final String runId;
    public final String presetName;
    public volatile Status status = Status.QUEUED;
    public volatile String message = "";
    public volatile long startedAtMillis;
    public final Map<String, StrategyProgress> strategies = new LinkedHashMap<>();
    final AtomicBoolean cancelled = new AtomicBoolean();

    /** Для серии повторений: число повторений, число завершённых и ход текущего повторения. */
    public volatile int repeats;
    public volatile int repeatsDone;
    public volatile RunProgress current;

    public RunProgress(String runId, String presetName) {
        this.runId = runId;
        this.presetName = presetName;
    }

    public boolean series() {
        return repeats > 0;
    }

    public double percent() {
        if (series()) {
            RunProgress c = current;
            double inRun = c == null || repeatsDone >= repeats ? 0 : c.percent();
            return (repeatsDone * 100.0 + inRun) / repeats;
        }
        if (strategies.isEmpty()) {
            return 0;
        }
        double sum = 0;
        for (StrategyProgress p : strategies.values()) {
            sum += p.percent;
        }
        return sum / strategies.size();
    }

    public void cancel() {
        cancelled.set(true);
        RunProgress c = current;
        if (c != null) {
            c.cancel();
        }
    }

    public boolean isCancelled() {
        return cancelled.get();
    }
}
