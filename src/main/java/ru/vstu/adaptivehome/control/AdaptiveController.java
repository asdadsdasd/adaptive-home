package ru.vstu.adaptivehome.control;

import ru.vstu.adaptivehome.config.ClimateConfig;
import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.MethodConfig;
import ru.vstu.adaptivehome.config.ScenarioConfig;
import ru.vstu.adaptivehome.config.WaterHeaterConfig;
import ru.vstu.adaptivehome.config.ZoneConfig;
import ru.vstu.adaptivehome.config.ZoneRole;
import ru.vstu.adaptivehome.model.DeviceKind;
import ru.vstu.adaptivehome.model.DeviceSpec;
import ru.vstu.adaptivehome.model.HomeLayout;
import ru.vstu.adaptivehome.model.ManualEvent;
import ru.vstu.adaptivehome.model.Observation;
import ru.vstu.adaptivehome.model.Period;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;

/**
 * Адаптивное предиктивное управление устройствами умного дома (алгоритм раздела 2.3.9).
 *
 * <p>В варианте {@link Variant#PROPOSED} реализует предлагаемый метод: на каждом шаге для каждой зоны
 * перебираются планы уставок из двух участков на горизонте H, их последствия прогнозируются по тепловой
 * модели, параметры которой идентифицируются онлайн рекуррентным МНК, и выбирается план с минимумом
 * критерия «стоимость энергии + λ·ожидаемый дискомфорт». Цель комфорта и её неопределённость даёт модель
 * предпочтений, уточняемая по ручным вмешательствам; ожидаемый дискомфорт взвешивается прогнозом
 * присутствия; вес λ подстраивается по ограничению на суточный дискомфорт (лагранжева релаксация).
 * Выбранные команды проходят слой-щит и арбитр мощности. Смена режима жизни отслеживается без отдельного
 * детектора: оценки предпочтений имеют шум процесса, а статистика присутствия — экспоненциальное забывание.
 * Компоненты отключаются флагами {@link MethodConfig} для абляционного анализа.
 *
 * <p>Вариант {@link Variant#MPC} — классическое прогнозирующее управление по модели [18]: тот же перебор
 * планов, но с паспортной тепловой моделью без идентификации, уставками комфорта из расписания пользователя,
 * постоянным весом дискомфорта и без щита; освещение, шторы и водонагреватель управляются сценариями.
 * {@link Variant#MPC_SHIELD} отличается от него только слоем-щитом и арбитром мощности — теми же, что у метода.
 */
public final class AdaptiveController implements Controller {

    public enum Variant { PROPOSED, MPC, MPC_SHIELD }

    private static final int MAX_EXPLANATIONS = 400;
    private static final double MAX_DEADBAND = 1.0;
    private static final double LIGHT_HOLD_MIN = 15;
    private static final double LIGHT_HOLD_EXTRA_MIN = 45;
    private static final double OCCUPANCY_DECAY_HOURS = 1.0;
    private static final double WATER_HEAT_CAPACITY = 0.001163;
    private static final double DT = Observation.STEP_HOURS;
    private static final int STEPS_PER_SLOT = Observation.STEPS_PER_DAY / SlotStatistics.SLOTS;

    private final String id;
    private final String title;
    private final Variant variant;
    private final HomeLayout layout;
    private final HomeConfig cfg;
    private final MethodConfig m;
    private final Shield shield;
    private final ScenarioController scenario;
    private final ThermalIdentifier[] thermal;
    private final SlotStatistics[] occupancy;
    private final SlotStatistics water;
    private final int[] sizes;
    private final int maxA;
    private final int horizon;
    private final int firstSegment;
    private final ControllerInsights insights = new ControllerInsights();
    private final Map<Rule, Integer> ruleHits = Shield.emptyCounts();
    private final double[][] priors;
    private final PreferenceModel prefs;

    private double lambda;
    private double dayDiscomfort;
    private boolean recording = true;

    private Observation prev;
    private int[] prevApplied;

    /** Прогноз выбранного плана по зонам (для объяснений). */
    private final double[] planTempHour;
    private final double[] planCost;

    public AdaptiveController(String id, String title, Variant variant, HomeLayout layout, MethodConfig method) {
        this.id = id;
        this.title = title;
        this.variant = variant;
        this.layout = layout;
        this.cfg = layout.config;
        this.m = method;
        boolean proposed = variant == Variant.PROPOSED;
        boolean shielded = proposed ? m.useShield() : variant == Variant.MPC_SHIELD;
        this.shield = shielded ? new Shield(layout) : null;
        this.scenario = new ScenarioController(layout);
        this.sizes = layout.actionSizes();
        this.maxA = Arrays.stream(sizes).max().orElse(1);
        this.horizon = Math.max(2, (int) Math.round(m.horizonHours() / DT));
        this.firstSegment = Math.max(1, Math.min(horizon - 1, (int) Math.round(m.firstSegmentHours() / DT)));

        int zones = layout.zoneCount();
        thermal = new ThermalIdentifier[zones];
        occupancy = new SlotStatistics[zones];
        boolean identify = proposed && m.useIdentification();
        double clearSkyShare = 1 - 0.75 * cfg.climate().cloudiness();
        for (int z = 0; z < zones; z++) {
            if (thermalDevice(z) >= 0) {
                ZoneConfig zc = layout.zones.get(z);
                thermal[z] = new ThermalIdentifier(m.priorResistance(), m.priorCapacity(),
                        zc.windowArea() * 0.35 * clearSkyShare, m.rlsForgetting(), !identify);
            }
            occupancy[z] = new SlotStatistics(0.5, m.occupancyRate());
        }
        water = new SlotStatistics(0.1, 0.1);
        this.priors = priorPreferences();
        double[] lux = new double[zones];
        Arrays.fill(lux, cfg.scenario().lightLuxThreshold() + 100);
        this.prefs = new PreferenceModel(priors, lux, m.sigma0(), m.sigmaV(), m.processNoise(), m.commonShare(),
                !(proposed && m.usePreferenceModel()));
        this.lambda = m.lambdaInit();
        this.planTempHour = new double[zones];
        this.planCost = new double[zones];
        insights.jointActions = layout.jointActionCount();
        long plans = 0;
        for (int z = 0; z < zones; z++) {
            int j = thermalDevice(z);
            if (j >= 0) {
                plans += (long) sizes[j] * sizes[j];
            }
        }
        insights.plansPerStep = plans;
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public String title() {
        return title;
    }

    private boolean proposed() {
        return variant == Variant.PROPOSED;
    }

    /** Отопительный прибор или кондиционер зоны (−1, если нет). */
    private int thermalDevice(int z) {
        return layout.radiator[z] >= 0 ? layout.radiator[z] : layout.airConditioner[z];
    }

    // ---------------------------------------------------------------- предпочтения

    /** Начальные оценки μ_k берутся из уставок существующих сценариев (раздел 2.3.3). */
    private double[][] priorPreferences() {
        ScenarioConfig sc = cfg.scenario();
        double[][] init = new double[layout.zoneCount()][Period.MODES];
        for (int z = 0; z < layout.zoneCount(); z++) {
            boolean bedroom = layout.zones.get(z).zoneRole() == ZoneRole.BEDROOM;
            for (int k = 0; k < Period.MODES; k++) {
                boolean night = k / 2 == Period.NIGHT.ordinal();
                init[z][k] = night ? (bedroom ? sc.nightTemp() : sc.comfortTemp()) : sc.comfortTemp();
                if (!cfg.heatingSeason()) {
                    init[z][k] = sc.acSetpoint();
                }
            }
        }
        return init;
    }

    /** Цель комфорта μ в зоне в момент hour. */
    private double target(int z, double hour, boolean workday) {
        if (proposed()) {
            return prefs.mean(z, Period.mode(hour, workday));
        }
        return cfg.heatingSeason() ? scenario.scheduledSetpoint(z, hour, workday) : cfg.scenario().acSetpoint();
    }

    /** Полуширина зоны нечувствительности κ·σ (формула 5). */
    private double deadband(int z, double hour, boolean workday, double nowHours) {
        if (proposed()) {
            return m.kappa() * Math.min(MAX_DEADBAND, prefs.sigma(z, Period.mode(hour, workday), nowHours));
        }
        return cfg.heatingSeason() ? 0.5 : 1.0;
    }

    // ---------------------------------------------------------------- суточный цикл

    @Override
    public void endOfDay(int day) {
        if (proposed() && m.useLagrange()) {
            // формула (11): λ ← [λ + η·(D_сут − d)]₊
            lambda = Math.min(m.lambdaMax(), Math.max(0, lambda + m.lambdaStep() * (dayDiscomfort - m.discomfortLimit())));
        }
        if (recording) {
            insights.lambdaByDay.add(lambda);
            insights.agentDiscomfortByDay.add(dayDiscomfort);
            double err = 0;
            int n = 0;
            double[] tau = new double[layout.zoneCount()];
            for (int z = 0; z < layout.zoneCount(); z++) {
                if (thermal[z] != null) {
                    err += thermal[z].takeRmse();
                    n++;
                    tau[z] = thermal[z].timeConstant();
                } else {
                    tau[z] = Double.NaN;
                }
            }
            insights.predictionErrorByDay.add(n == 0 ? 0 : err / n);
            insights.timeConstantByDay.add(tau);
        }
        dayDiscomfort = 0;
    }

    // ---------------------------------------------------------------- цикл управления

    @Override
    public int[] decide(Observation obs) {
        double hours = obs.step * DT;
        for (ManualEvent ev : obs.manualEvents) {
            handleManualEvent(ev, obs, hours);
        }
        learn(obs, hours);
        accumulateDiscomfort(obs, hours);

        Shield.Evaluation ev = shield != null ? shield.evaluate(obs) : null;
        float[] utility = new float[sizes.length * maxA];
        int[] action = obs.commands.clone();
        int[] wanted = obs.commands.clone();

        for (int z = 0; z < layout.zoneCount(); z++) {
            int j = thermalDevice(z);
            if (j < 0) {
                continue;
            }
            boolean[] allowed = ev == null ? null : ev.allowed[j];
            if (obs.hold[j]) {
                utility[j * maxA + obs.commands[j]] = 0;
                continue;
            }
            int best = plan(obs, z, j, allowed, utility, hours);
            wanted[j] = best;
            action[j] = best;
        }

        if (proposed()) {
            for (int z = 0; z < layout.zoneCount(); z++) {
                setDiscrete(obs, layout.light[z], light(obs, z), utility, ev, action, wanted);
                setDiscrete(obs, layout.blinds[z], blinds(obs, z), utility, ev, action, wanted);
            }
            setDiscrete(obs, layout.waterHeater, waterHeater(obs, hours), utility, ev, action, wanted);
        } else {
            int[] sc = scenario.decide(obs);
            for (int j = 0; j < sizes.length; j++) {
                DeviceKind k = layout.devices.get(j).kind();
                if (k == DeviceKind.RADIATOR || k == DeviceKind.AIR_CONDITIONER) {
                    continue;
                }
                if (shield != null) {
                    setDiscrete(obs, j, sc[j], utility, ev, action, wanted);
                } else if (!obs.hold[j]) {
                    action[j] = sc[j];
                }
            }
        }

        Shield.Projection projection = null;
        if (shield != null) {
            if (!shield.isSafe(obs, ev.allowed, wanted)) {
                for (int j = 0; j < sizes.length; j++) {
                    Rule r = ev.reasons[j][wanted[j]];
                    if (!obs.hold[j] && r != null) {
                        ruleHits.merge(r, 1, Integer::sum);
                    }
                }
                insights.shieldCorrections++;
            }
            projection = shield.project(obs, ev.allowed, action, utility, maxA);
            if (!projection.downgraded().isEmpty()) {
                insights.arbiterCorrections++;
                ruleHits.merge(Rule.POWER_LIMIT, 1, Integer::sum);
            }
            action = projection.action();
        }

        if (recording) {
            explain(obs, hours, action, wanted, ev, projection);
        }
        prev = obs;
        prevApplied = action.clone();
        for (int j = 0; j < action.length; j++) {
            if (obs.hold[j]) {
                prevApplied[j] = obs.commands[j];
            }
        }
        return action;
    }

    /** Команда устройства без перебора планов: щит проверяет допустимость, полезность — для арбитра. */
    private void setDiscrete(Observation obs, int j, int command, float[] utility, Shield.Evaluation ev, int[] action,
                             int[] wanted) {
        if (j < 0) {
            return;
        }
        if (obs.hold[j]) {
            command = obs.commands[j];
        }
        wanted[j] = command;
        boolean[] allowed = ev == null ? null : ev.allowed[j];
        if (allowed != null && !allowed[command]) {
            for (int a = 0; a < sizes[j]; a++) {
                if (allowed[a]) {
                    command = a;
                    break;
                }
            }
        }
        action[j] = command;
        DeviceKind kind = layout.devices.get(j).kind();
        for (int a = 0; a < sizes[j]; a++) {
            // для арбитра: отложить нагрев воды дешевле, чем снизить освещённость при людях
            double loss = kind == DeviceKind.WATER_HEATER ? 0.05 : 0.5;
            utility[j * maxA + a] = (float) (-loss * Math.abs(a - command));
        }
    }

    // ---------------------------------------------------------------- обучение моделей

    private void learn(Observation obs, double hours) {
        boolean adaptive = proposed();
        for (int z = 0; z < layout.zoneCount(); z++) {
            if (adaptive && m.useOccupancyForecast()) {
                occupancy[z].observe(obs.hour, obs.workday, Shield.occupied(obs, z), 1);
            }
        }
        if (adaptive && layout.waterHeater >= 0) {
            water.observe(obs.hour, obs.workday, obs.hotWaterDrawKwh > 0, obs.hotWaterDrawKwh);
        }
        if (prev == null) {
            return;
        }
        double tOthersBase = mean(prev.zoneTemp);
        for (int z = 0; z < layout.zoneCount(); z++) {
            if (thermal[z] == null || prev.windowOpen[z] || obs.windowOpen[z]) {
                continue;
            }
            double t = prev.zoneTemp[z];
            double q = deviceHeat(z, prevApplied, t) + lampHeat(z, prevApplied);
            double others = othersMean(prev.zoneTemp, z, tOthersBase);
            double s = solar(prev.hour) * blindsGain(z, prevApplied);
            double[] phi = ThermalIdentifier.regressors(t, prev.outdoorTemp, q, others, s);
            thermal[z].update(phi, (obs.zoneTemp[z] - t) / DT);
        }
    }

    private void accumulateDiscomfort(Observation obs, double hours) {
        for (int z = 0; z < layout.zoneCount(); z++) {
            if (thermal[z] == null || !Shield.occupied(obs, z)) {
                continue;
            }
            double dev = Math.max(0, Math.abs(obs.zoneTemp[z] - target(z, obs.hour, obs.workday))
                    - deadband(z, obs.hour, obs.workday, hours));
            dayDiscomfort += dev * dev * DT;
        }
    }

    private void handleManualEvent(ManualEvent ev, Observation obs, double hours) {
        DeviceSpec d = layout.devices.get(ev.device());
        if (!proposed() || d.zone() < 0) {
            return;
        }
        int z = d.zone();
        if (d.kind() == DeviceKind.LIGHT) {
            prefs.observeLux(z, ev.value());
            return;
        }
        if (d.kind() != DeviceKind.RADIATOR && d.kind() != DeviceKind.AIR_CONDITIONER) {
            return;
        }
        int mode = obs.mode();
        PreferenceModel.Update u = prefs.observe(z, mode, ev.value(), hours);
        if (recording) {
            addExplanation(obs, d.name(), "—", d.labels()[ev.command()], String.format(Locale.ROOT,
                    "Ручное вмешательство пользователя (%s). Оценка предпочтения в режиме «%s» уточнена "
                            + "фильтром Калмана: %s ± %s → %s ± %s °C (коэффициент усиления %s).",
                    layout.zones.get(z).name(), Period.modeTitle(mode), fmt(u.priorMean()), fmt(u.priorSigma()),
                    fmt(u.posteriorMean()), fmt(u.posteriorSigma()), fmt(u.gain())), false);
        }
    }

    // ---------------------------------------------------------------- прогнозирующий выбор уставки

    /**
     * Перебор планов (c₁ на первом участке, c₂ на остальной части горизонта) и выбор команды c₁ с минимумом
     * критерия J = Σ цена·энергия + λ·Σ p_присут·max(0, |T − μ| − κσ)²·Δt (формулы 22–24).
     *
     * @return выбранная команда; в utility записываются −min_{c₂} J(c₁, c₂) для арбитра мощности
     */
    private int plan(Observation obs, int z, int j, boolean[] allowed, float[] utility, double hours) {
        DeviceSpec d = layout.devices.get(j);
        ZoneConfig zc = layout.zones.get(z);
        ThermalIdentifier model = thermal[z];
        double tOthers = othersMean(obs.zoneTemp, z, mean(obs.zoneTemp));
        double blinds = blindsGain(z, obs.commands);
        boolean electric = d.kind() == DeviceKind.AIR_CONDITIONER || zc.radiatorElectric();
        double lam = proposed() ? lambda : m.lambdaInit();
        boolean occupiedNow = Shield.occupied(obs, z);

        double[] tOut = new double[horizon];
        double[] sun = new double[horizon];
        double[] price = new double[horizon];
        double[] mu = new double[horizon];
        double[] dead = new double[horizon];
        double[] weight = new double[horizon];
        double amp = cfg.climate().dailyAmplitude();
        double base = Math.cos(2 * Math.PI * (obs.hour - 15) / 24);
        for (int k = 0; k < horizon; k++) {
            double h = (obs.hour + (k + 1) * DT) % 24;
            tOut[k] = obs.outdoorTemp + amp * (Math.cos(2 * Math.PI * (h - 15) / 24) - base);
            sun[k] = solar(h) * blinds;
            price[k] = electric ? cfg.energy().tariff(h) : cfg.energy().heatPrice();
            mu[k] = target(z, h, obs.workday);
            dead[k] = deadband(z, h, obs.workday, hours);
            weight[k] = presence(z, h, obs.workday, occupiedNow, (k + 1) * DT) * DT * lam;
        }

        double bestJ = Double.MAX_VALUE;
        int best = obs.commands[j];
        double[] jOf = new double[sizes[j]];
        Arrays.fill(jOf, Double.NaN);
        double bestHourTemp = obs.zoneTemp[z];
        double bestCost = 0;
        int hourStep = Math.min(horizon, (int) Math.round(1.0 / DT)) - 1;
        for (int c1 = 0; c1 < sizes[j]; c1++) {
            if (allowed != null && !allowed[c1]) {
                continue;
            }
            // первый участок
            double t = obs.zoneTemp[z];
            double cost1 = 0;
            double disc1 = 0;
            double tHour = t;
            for (int k = 0; k < firstSegment; k++) {
                double[] qe = heatAndPower(d, zc, c1, t);
                cost1 += qe[1] * DT * price[k];
                t += DT * model.rate(t, tOut[k], qe[0], tOthers, sun[k]);
                double dev = Math.max(0, Math.abs(t - mu[k]) - dead[k]);
                disc1 += weight[k] * dev * dev;
                if (k == hourStep) {
                    tHour = t;
                }
            }
            double tMid = t;
            double bestRest = Double.MAX_VALUE;
            double restHour = tHour;
            double restCost = 0;
            for (int c2 = 0; c2 < sizes[j]; c2++) {
                if (!admissibleLater(d, zc, c2)) {
                    continue;
                }
                double tt = tMid;
                double cost2 = 0;
                double disc2 = 0;
                double th = tHour;
                for (int k = firstSegment; k < horizon; k++) {
                    double[] qe = heatAndPower(d, zc, c2, tt);
                    cost2 += qe[1] * DT * price[k];
                    tt += DT * model.rate(tt, tOut[k], qe[0], tOthers, sun[k]);
                    double dev = Math.max(0, Math.abs(tt - mu[k]) - dead[k]);
                    disc2 += weight[k] * dev * dev;
                    if (k == hourStep) {
                        th = tt;
                    }
                    if (cost2 + disc2 >= bestRest) {
                        break;
                    }
                }
                if (cost2 + disc2 < bestRest) {
                    bestRest = cost2 + disc2;
                    restHour = th;
                    restCost = cost2;
                }
            }
            double total = cost1 + disc1 + bestRest;
            jOf[c1] = total;
            utility[j * maxA + c1] = (float) -total;
            if (total < bestJ) {
                bestJ = total;
                best = c1;
                bestHourTemp = restHour;
                bestCost = cost1 + restCost;
            }
        }
        int current = obs.commands[j];
        if (best != current && !Double.isNaN(jOf[current]) && jOf[current] <= bestJ + m.switchThreshold()) {
            best = current;
        }
        planTempHour[z] = bestHourTemp;
        planCost[z] = bestCost;
        for (int a = 0; a < sizes[j]; a++) {
            if (Double.isNaN(jOf[a])) {
                utility[j * maxA + a] = (float) -(bestJ + 1e6);
            }
        }
        return best;
    }

    /** Команды второго участка плана: без ограничений, зависящих от текущего состояния. */
    private static boolean admissibleLater(DeviceSpec d, ZoneConfig zc, int c) {
        return d.kind() != DeviceKind.RADIATOR || d.values()[c] >= zc.minTempUnoccupied();
    }

    /**
     * Вероятность присутствия в зоне через lead часов: прогноз по статистике прошлых суток, не меньше
     * затухающей вероятности сохранения текущего присутствия.
     */
    private double presence(int z, double hour, boolean workday, boolean occupiedNow, double lead) {
        if (!proposed()) {
            return 1.0;
        }
        double persist = occupiedNow ? Math.exp(-lead / OCCUPANCY_DECAY_HOURS) : 0;
        if (!m.useOccupancyForecast()) {
            return occupiedNow ? 1.0 : 0.0;
        }
        return Math.max(persist, occupancy[z].probability(hour, workday));
    }

    /** Модель исполнительного устройства: {тепловая мощность в зону, кВт; потребляемая мощность, кВт}. */
    private static double[] heatAndPower(DeviceSpec d, ZoneConfig zc, int command, double t) {
        double v = d.values()[command];
        if (d.kind() == DeviceKind.RADIATOR) {
            // термостатическая головка: пропорциональное открытие клапана в полосе 1 °C
            double q = clamp(v + 0.5 - t, 0, 1) * zc.radiatorKw();
            return new double[] {q, q};
        }
        if (command == 0) {
            return new double[] {0, 0};
        }
        double frac = clamp(t - v + 0.5, 0, 1);
        return new double[] {-frac * zc.acCoolingKw(), Math.max(0.05, frac) * zc.acElectricKw()};
    }

    private double deviceHeat(int z, int[] commands, double t) {
        int j = thermalDevice(z);
        return j < 0 ? 0 : heatAndPower(layout.devices.get(j), layout.zones.get(z), commands[j], t)[0];
    }

    private double lampHeat(int z, int[] commands) {
        int l = layout.light[z];
        return l < 0 ? 0 : layout.devices.get(l).values()[commands[l]] * layout.zones.get(z).lampKw();
    }

    /** Относительная интенсивность солнечной радиации при ясном небе по времени восхода и заката. */
    private double solar(double hour) {
        ClimateConfig c = cfg.climate();
        if (hour <= c.sunrise() || hour >= c.sunset()) {
            return 0;
        }
        return Math.sin(Math.PI * (hour - c.sunrise()) / (c.sunset() - c.sunrise()));
    }

    private double blindsGain(int z, int[] commands) {
        int b = layout.blinds[z];
        if (b < 0) {
            return 1.0;
        }
        double pos = layout.devices.get(b).values()[commands[b]];
        return pos <= 0 ? 0.15 : pos < 1 ? 0.55 : 1.0;
    }

    private static double mean(double[] v) {
        double s = 0;
        for (double x : v) {
            s += x;
        }
        return s / v.length;
    }

    private static double othersMean(double[] temps, int z, double mean) {
        int n = temps.length;
        return n > 1 ? (mean * n - temps[z]) / (n - 1) : temps[z];
    }

    // ---------------------------------------------------------------- освещение, шторы, водонагреватель

    /** Минимальный уровень светильника, обеспечивающий предпочитаемую освещённость при людях в зоне. */
    private int light(Observation obs, int z) {
        int l = layout.light[z];
        if (l < 0) {
            return -1;
        }
        DeviceSpec d = layout.devices.get(l);
        ZoneConfig zc = layout.zones.get(z);
        boolean awake = obs.hour >= 6 && obs.hour < 23.5;
        // время удержания света после последнего движения растёт с прогнозируемой вероятностью присутствия
        double p = m.useOccupancyForecast() ? occupancy[z].probability(obs.hour, obs.workday) : 0;
        if (!awake || obs.minutesSinceMotion[z] > LIGHT_HOLD_MIN + LIGHT_HOLD_EXTRA_MIN * p) {
            return 0;
        }
        double wanted = prefs.luxMean(z) - m.kappa() * Math.min(prefs.luxSigma(z), 100);
        double daylight = obs.zoneLux[z] - d.values()[obs.commands[l]] * zc.lampLux();
        for (int a = 0; a < d.size(); a++) {
            if (daylight + d.values()[a] * zc.lampLux() >= wanted) {
                return a;
            }
        }
        return d.size() - 1;
    }

    /**
     * Шторы: в отопительный сезон открыты в светлое время для солнечных теплопоступлений; в сезон охлаждения
     * при солнце закрываются в пустой зоне и прикрываются наполовину при людях, если в зоне теплее цели.
     */
    private int blinds(Observation obs, int z) {
        int b = layout.blinds[z];
        if (b < 0) {
            return -1;
        }
        int open = layout.devices.get(b).size() - 1;
        boolean sun = solar(obs.hour) > 0;
        if (!sun) {
            return 0;
        }
        if (cfg.heatingSeason()) {
            return open;
        }
        double mu = target(z, obs.hour, obs.workday);
        if (obs.zoneTemp[z] < mu) {
            return open;
        }
        return Shield.occupied(obs, z) ? 1 : 0;
    }

    /**
     * Водонагреватель: в льготный тариф бак нагревается до максимума (аккумулирование), в остальное время
     * температура поддерживается с запасом на ожидаемый в ближайшие 2 ч разбор воды.
     */
    private int waterHeater(Observation obs, double hours) {
        int w = layout.waterHeater;
        if (w < 0) {
            return -1;
        }
        WaterHeaterConfig wh = cfg.waterHeater();
        double cap = wh.tankLiters() * WATER_HEAT_CAPACITY;
        // вероятность оценивается на шаг; на получасовой интервал приходится STEPS_PER_SLOT шагов
        double expected = 0;
        for (int s = 0; s < 4; s++) {
            double h = (obs.hour + 0.5 * s) % 24;
            double amount = water.amount(h, obs.workday);
            expected += STEPS_PER_SLOT * water.probability(h, obs.workday) * (amount > 0 ? amount : 1.0);
        }
        double target = expected > 0.3 ? wh.comfortTemp() + 3 + expected / cap : wh.comfortTemp() - 5;
        double cheapest = Math.min(cfg.energy().nightTariff(), cfg.energy().dayTariff());
        if (obs.tariff <= cheapest + 1e-9) {
            target = Math.max(target, wh.maxTemp() - 3);
        }
        target = Math.min(target, wh.maxTemp() - 1);
        int current = obs.commands[w];
        // в интервал ожидаемого разбора нагреватель остаётся включённым, чтобы восполнять расход сразу
        double drawNow = STEPS_PER_SLOT * water.probability(obs.hour, obs.workday);
        if (drawNow > 0.3 && obs.tankTemp < wh.maxTemp() - 1) {
            return 1;
        }
        if (obs.tankTemp < target - 1.5) {
            return 1;
        }
        if (obs.tankTemp >= target) {
            return 0;
        }
        return current;
    }

    // ---------------------------------------------------------------- объяснения (раздел 2.3.8)

    private void explain(Observation obs, double hours, int[] action, int[] wanted, Shield.Evaluation ev,
                         Shield.Projection projection) {
        for (int j = 0; j < sizes.length; j++) {
            if (obs.hold[j] || action[j] == obs.commands[j]) {
                continue;
            }
            DeviceSpec d = layout.devices.get(j);
            StringBuilder why = new StringBuilder();
            if (d.zone() >= 0) {
                int z = d.zone();
                ZoneConfig zc = layout.zones.get(z);
                boolean occ = Shield.occupied(obs, z);
                switch (d.kind()) {
                    case RADIATOR, AIR_CONDITIONER -> {
                        why.append(String.format(Locale.ROOT, "%s: %s °C, режим «%s», ", zc.name(),
                                fmt(obs.zoneTemp[z]), Period.modeTitle(obs.mode())));
                        why.append(occ ? "в зоне есть люди" : "в зоне никого нет "
                                + Math.min(obs.minutesSinceMotion[z], 999) + " мин");
                        if (proposed()) {
                            why.append(String.format(Locale.ROOT, " (вероятность присутствия через 1 ч %s)",
                                    fmt2(presence(z, (obs.hour + 1) % 24, obs.workday, occ, 1.0))));
                            why.append(String.format(Locale.ROOT, ", оценка предпочтения %s ± %s °C",
                                    fmt(prefs.mean(z, obs.mode())), fmt(prefs.sigma(z, obs.mode(), hours))));
                        } else {
                            why.append(String.format(Locale.ROOT, ", уставка расписания %s °C",
                                    fmt(target(z, obs.hour, obs.workday))));
                        }
                        why.append(String.format(Locale.ROOT,
                                "; модель зоны R = %s °C/кВт, C = %s кВт·ч/°C; прогноз через 1 ч %s °C, "
                                        + "затраты на горизонте %s руб., λ = %s",
                                fmt(thermal[z].resistance()), fmt2(thermal[z].capacity()), fmt(planTempHour[z]),
                                fmt(planCost[z]), fmt(proposed() ? lambda : m.lambdaInit())));
                        boolean raising = d.values()[action[j]] > d.values()[obs.commands[j]];
                        if (!occ && raising && d.kind() == DeviceKind.RADIATOR) {
                            why.append(", предварительный прогрев к ожидаемому присутствию");
                        }
                    }
                    case LIGHT -> why.append(String.format(Locale.ROOT,
                            "%s: освещённость %.0f лк, %s, предпочитаемая освещённость %.0f лк", zc.name(),
                            obs.zoneLux[z], occ ? "в зоне есть люди" : "в зоне никого нет", prefs.luxMean(z)));
                    case BLINDS -> why.append(String.format(Locale.ROOT, "%s: %s °C, наружная %s °C, %s",
                            zc.name(), fmt(obs.zoneTemp[z]), fmt(obs.outdoorTemp),
                            solar(obs.hour) > 0 ? "светлое время суток" : "тёмное время суток"));
                    default -> {
                    }
                }
            } else {
                why.append(String.format(Locale.ROOT, "Вода в баке %.0f °C, тариф %s руб./кВт·ч",
                        obs.tankTemp, fmt(obs.tariff)));
            }
            why.append('.');
            boolean corrected = false;
            if (ev != null && action[j] != wanted[j]) {
                Rule r = ev.reasons[j][wanted[j]];
                if (r != null) {
                    why.append(" Щит: команда «").append(d.labels()[wanted[j]])
                            .append("» отклонена (").append(r.title().toLowerCase(Locale.ROOT)).append(").");
                    corrected = true;
                }
            }
            if (projection != null && projection.downgraded().contains(j)) {
                why.append(String.format(Locale.ROOT, " Арбитр мощности: нагрузка %s кВт превышала лимит %s кВт.",
                        fmt(projection.powerBefore()), fmt(cfg.energy().maxPowerKw())));
                corrected = true;
            }
            addExplanation(obs, d.name(), d.labels()[obs.commands[j]], d.labels()[action[j]], why.toString(),
                    corrected);
        }
    }

    private void addExplanation(Observation obs, String device, String from, String to, String text, boolean shield) {
        int minutes = (int) Math.round(obs.hour * 60);
        insights.explanations.add(new ControllerInsights.Explanation(obs.step, obs.day,
                String.format("%02d:%02d", minutes / 60 % 24, minutes % 60), device, from, to, text, shield));
        if (insights.explanations.size() > MAX_EXPLANATIONS) {
            insights.explanations.remove(0);
        }
    }

    // ---------------------------------------------------------------- отчёт

    /** Заполнить таблицу «оценка предпочтения — истинное значение» по функции truth(зона, режим). */
    public void fillPreferenceTable(BiFunction<Integer, Integer, Double> truth, double hours) {
        insights.preferences = new ArrayList<>();
        if (!proposed() || !m.usePreferenceModel()) {
            return;
        }
        for (int z = 0; z < layout.zoneCount(); z++) {
            if (thermal[z] == null) {
                continue;
            }
            for (int k = 0; k < Period.MODES; k++) {
                insights.preferences.add(new ControllerInsights.PreferenceRow(layout.zones.get(z).name(),
                        Period.modeTitle(k), prefs.mean(z, k), prefs.sigma(z, k, hours), truth.apply(z, k)));
            }
        }
    }

    /** Заполнить таблицу идентифицированных параметров тепловых моделей зон. */
    public void fillThermalTable() {
        insights.thermalModel = new ArrayList<>();
        for (int z = 0; z < layout.zoneCount(); z++) {
            if (thermal[z] == null) {
                continue;
            }
            ZoneConfig zc = layout.zones.get(z);
            insights.thermalModel.add(new ControllerInsights.ThermalRow(zc.name(), m.priorResistance(),
                    m.priorCapacity(), thermal[z].resistance(), thermal[z].capacity(), zc.thermalResistance(),
                    zc.heatCapacity()));
        }
    }

    @Override
    public ControllerInsights insights() {
        Map<String, Integer> hits = new LinkedHashMap<>();
        ruleHits.forEach((r, v) -> hits.put(r.name(), v));
        insights.shieldRuleHits = hits;
        return insights;
    }

    /** Отключить запись журналов (используется при работе с реальными устройствами без отчёта). */
    public void setRecording(boolean recording) {
        this.recording = recording;
    }

    public double lambda() {
        return lambda;
    }

    /** Текущая оценка предпочтения в зоне или NaN, если стратегия не ведёт модель предпочтений либо зона без отопления. */
    public double preferenceEstimate(int zone, double hour, boolean workday) {
        return proposed() && thermal[zone] != null ? prefs.mean(zone, Period.mode(hour, workday)) : Double.NaN;
    }

    public PreferenceModel preferences() {
        return prefs;
    }

    public ThermalIdentifier thermalModel(int zone) {
        return thermal[zone];
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static String fmt(double v) {
        return String.format(Locale.ROOT, "%.1f", v).replace('.', ',');
    }

    static String fmt2(double v) {
        return String.format(Locale.ROOT, "%.2f", v).replace('.', ',');
    }
}
