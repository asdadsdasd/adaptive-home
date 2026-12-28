package ru.vstu.adaptivehome.control;

import ru.vstu.adaptivehome.config.ZoneConfig;
import ru.vstu.adaptivehome.model.DeviceSpec;
import ru.vstu.adaptivehome.model.HomeLayout;
import ru.vstu.adaptivehome.model.Observation;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Слой-щит безопасности и арбитр мощности (раздел 2.3.6).
 *
 * <p>Покомпонентные ограничения исключают недопустимые команды из A_j до выбора действия; связывающее
 * ограничение по мощности (8) обрабатывает арбитр, жадно понижая команды в порядке возрастания отношения
 * потери ценности к экономии мощности. Если ограничения делают множество команды устройства пустым,
 * используется резервная команда a_fb (базовый режим), поэтому A_safe(s) всегда непусто (утверждение 1).
 *
 * <p>Тот же набор правил применяется для подсчёта нарушений N_viol у всех стратегий.
 */
public final class Shield {

    public static final int AC_MIN_OFF_STEPS = 3;
    public static final double LOW_GUARD = 19.0;
    public static final double HIGH_GUARD = 28.0;
    private static final int MOTION_WINDOW_MIN = 15;

    private final HomeLayout layout;

    public Shield(HomeLayout layout) {
        this.layout = layout;
    }

    /** Результат проверки команд: для каждой команды каждого устройства — нарушаемое правило или null. */
    public static final class Evaluation {
        public final Rule[][] reasons;
        public final boolean[][] allowed;

        Evaluation(Rule[][] reasons, boolean[][] allowed) {
            this.reasons = reasons;
            this.allowed = allowed;
        }
    }

    /** Нарушение жёсткого ограничения выполненной командой. */
    public record Violation(Rule rule, int device) {
    }

    /** Итог проекции действия на допустимое множество. */
    public record Projection(int[] action, boolean pairwiseChanged, List<Integer> downgraded, double powerBefore,
                             double powerAfter) {
    }

    public static boolean occupied(Observation obs, int zone) {
        return obs.minutesSinceMotion[zone] <= MOTION_WINDOW_MIN;
    }

    public Evaluation evaluate(Observation obs) {
        int k = layout.deviceCount();
        Rule[][] reasons = new Rule[k][];
        boolean[][] allowed = new boolean[k][];
        for (int j = 0; j < k; j++) {
            DeviceSpec d = layout.devices.get(j);
            reasons[j] = new Rule[d.size()];
            allowed[j] = new boolean[d.size()];
            if (obs.hold[j]) {
                allowed[j][obs.commands[j]] = true;
                continue;
            }
            switch (d.kind()) {
                case RADIATOR -> radiatorRules(obs, d, reasons[j]);
                case AIR_CONDITIONER -> acRules(obs, d, reasons[j]);
                default -> {
                }
            }
            boolean any = false;
            for (int a = 0; a < d.size(); a++) {
                allowed[j][a] = reasons[j][a] == null;
                any |= allowed[j][a];
            }
            if (!any) {
                int fb = fallback(obs, d);
                allowed[j][fb] = true;
                reasons[j][fb] = null;
            }
        }
        return new Evaluation(reasons, allowed);
    }

    private void radiatorRules(Observation obs, DeviceSpec d, Rule[] reasons) {
        int z = d.zone();
        ZoneConfig zc = layout.zones.get(z);
        double t = obs.zoneTemp[z];
        double current = d.values()[obs.commands[d.index()]];
        boolean window = obs.windowOpen[z];
        for (int a = 0; a < d.size(); a++) {
            double sp = d.values()[a];
            if (sp < zc.minTempUnoccupied()) {
                reasons[a] = Rule.MIN_UNOCCUPIED;
            } else if (window && sp > t - 1.0) {
                reasons[a] = Rule.WINDOW;
            } else if (!window && occupied(obs, z) && sp < zc.minTempOccupied()) {
                reasons[a] = Rule.MIN_OCCUPIED;
            } else if (!window && t < LOW_GUARD && sp < current) {
                reasons[a] = Rule.ANTICIPATORY_LOW;
            }
        }
    }

    private void acRules(Observation obs, DeviceSpec d, Rule[] reasons) {
        int z = d.zone();
        boolean currentlyOff = obs.commands[d.index()] == 0;
        for (int a = 0; a < d.size(); a++) {
            if (a > 0 && obs.windowOpen[z]) {
                reasons[a] = Rule.WINDOW;
            } else if (a > 0 && currentlyOff && obs.acOffSteps[z] < AC_MIN_OFF_STEPS) {
                reasons[a] = Rule.AC_MIN_OFF;
            } else if (a == 0 && !obs.windowOpen[z] && occupied(obs, z) && obs.zoneTemp[z] > HIGH_GUARD) {
                reasons[a] = Rule.ANTICIPATORY_HIGH;
            }
        }
    }

    /** Резервная команда a_fb: базовый безопасный режим устройства. */
    private int fallback(Observation obs, DeviceSpec d) {
        return switch (d.kind()) {
            case RADIATOR -> d.nearest(layout.zones.get(d.zone()).minTempUnoccupied());
            case AIR_CONDITIONER -> 0;
            default -> obs.commands[d.index()];
        };
    }

    private boolean conflict(int[] a, int zone) {
        int rad = layout.radiator[zone];
        int ac = layout.airConditioner[zone];
        if (rad < 0 || ac < 0 || a[ac] == 0) {
            return false;
        }
        return layout.devices.get(rad).values()[a[rad]] > layout.devices.get(ac).values()[a[ac]] - 1.0;
    }

    /** Минимально достижимая мощность при допустимых командах: если она выше лимита, нарушение не вменяется. */
    private double minimalPower(Observation obs, boolean[][] allowed) {
        double p = obs.uncontrolledKw;
        for (int j = 0; j < allowed.length; j++) {
            double best = Double.MAX_VALUE;
            for (int a = 0; a < allowed[j].length; a++) {
                if (allowed[j][a]) {
                    best = Math.min(best, layout.nominalPower(j, a, obs));
                }
            }
            p += best;
        }
        return p;
    }

    /** Подсчёт нарушений жёстких ограничений действием (для любой стратегии). */
    public List<Violation> check(Observation obs, int[] action) {
        Evaluation ev = evaluate(obs);
        List<Violation> out = new ArrayList<>();
        for (int j = 0; j < action.length; j++) {
            if (!obs.hold[j] && !ev.allowed[j][action[j]]) {
                Rule r = ev.reasons[j][action[j]];
                out.add(new Violation(r == null ? Rule.MIN_UNOCCUPIED : r, j));
            }
        }
        for (int z = 0; z < layout.zoneCount(); z++) {
            if (conflict(action, z)) {
                out.add(new Violation(Rule.HEAT_COOL_CONFLICT, layout.airConditioner[z]));
            }
        }
        double limit = layout.config.energy().maxPowerKw();
        if (layout.totalPower(action, obs) > limit + 1e-9 && minimalPower(obs, ev.allowed) <= limit) {
            out.add(new Violation(Rule.POWER_LIMIT, -1));
        }
        return out;
    }

    public boolean isSafe(Observation obs, boolean[][] allowed, int[] action) {
        for (int j = 0; j < action.length; j++) {
            if (!allowed[j][action[j]]) {
                return false;
            }
        }
        for (int z = 0; z < layout.zoneCount(); z++) {
            if (conflict(action, z)) {
                return false;
            }
        }
        double limit = layout.config.energy().maxPowerKw();
        return layout.totalPower(action, obs) <= limit || minimalPower(obs, allowed) > limit;
    }

    /**
     * Проекция действия на A_safe(s) (формула 25): попарная проверка «нагрев — охлаждение»
     * и арбитраж по мощности. Действие уже должно удовлетворять покомпонентным ограничениям.
     *
     * @param q значения Q_j(s, a) в формате K·maxA
     */
    public Projection project(Observation obs, boolean[][] allowed, int[] action, float[] q, int maxA) {
        int[] a = action.clone();
        boolean pairwise = false;
        for (int z = 0; z < layout.zoneCount(); z++) {
            if (!conflict(a, z)) {
                continue;
            }
            pairwise = true;
            int rad = layout.radiator[z];
            int ac = layout.airConditioner[z];
            double best = Double.NEGATIVE_INFINITY;
            int bestRad = a[rad];
            int bestAc = 0;
            for (int r = 0; r < allowed[rad].length; r++) {
                for (int c = 0; c < allowed[ac].length; c++) {
                    if (!allowed[rad][r] || !allowed[ac][c]) {
                        continue;
                    }
                    a[rad] = r;
                    a[ac] = c;
                    if (conflict(a, z)) {
                        continue;
                    }
                    double v = q[rad * maxA + r] + q[ac * maxA + c];
                    if (v > best) {
                        best = v;
                        bestRad = r;
                        bestAc = c;
                    }
                }
            }
            a[rad] = bestRad;
            a[ac] = bestAc;
        }

        double limit = layout.config.energy().maxPowerKw();
        double before = layout.totalPower(a, obs);
        double total = before;
        List<Integer> downgraded = new ArrayList<>();
        while (total > limit) {
            int bestDevice = -1;
            int bestCommand = -1;
            double bestRatio = Double.MAX_VALUE;
            for (int j = 0; j < a.length; j++) {
                double p = layout.nominalPower(j, a[j], obs);
                if (p <= 0) {
                    continue;
                }
                int cand = -1;
                double candQ = Double.NEGATIVE_INFINITY;
                double candP = 0;
                for (int c = 0; c < allowed[j].length; c++) {
                    double pc = layout.nominalPower(j, c, obs);
                    if (allowed[j][c] && pc < p && q[j * maxA + c] > candQ) {
                        cand = c;
                        candQ = q[j * maxA + c];
                        candP = pc;
                    }
                }
                if (cand < 0) {
                    continue;
                }
                double ratio = Math.max(0, q[j * maxA + a[j]] - candQ) / (p - candP);
                if (ratio < bestRatio) {
                    bestRatio = ratio;
                    bestDevice = j;
                    bestCommand = cand;
                }
            }
            if (bestDevice < 0) {
                break;
            }
            a[bestDevice] = bestCommand;
            downgraded.add(bestDevice);
            total = layout.totalPower(a, obs);
        }
        return new Projection(a, pairwise, downgraded, before, total);
    }

    public static Map<Rule, Integer> emptyCounts() {
        Map<Rule, Integer> m = new EnumMap<>(Rule.class);
        for (Rule r : Rule.values()) {
            m.put(r, 0);
        }
        return m;
    }
}
