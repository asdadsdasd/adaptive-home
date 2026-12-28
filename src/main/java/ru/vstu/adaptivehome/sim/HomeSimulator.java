package ru.vstu.adaptivehome.sim;

import ru.vstu.adaptivehome.config.ClimateConfig;
import ru.vstu.adaptivehome.config.HomeConfig;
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
import java.util.List;
import java.util.SplittableRandom;

/**
 * Среда моделирования квартиры с программным интерфейсом «сброс – шаг» (reset/step).
 *
 * <p>Включает тепловую модель 1R1C для каждой зоны (формула 19), модель погоды и солнечной радиации,
 * генератор распорядка жильцов, неуправляемую нагрузку, накопительный водонагреватель и модель ручных
 * вмешательств: жилец, испытывающий дискомфорт, с некоторой вероятностью сам меняет команду устройства
 * и удерживает её заданное время. Истинные предпочтения жильцов системе управления не сообщаются.
 *
 * <p>Экзогенные случайные процессы (погода, распорядок, нагрузка) используют отдельные генераторы,
 * поэтому при одинаковом зерне все стратегии работают в одинаковых внешних условиях.
 */
public final class HomeSimulator {

    private static final double DT = Observation.STEP_HOURS;
    private static final double INTER_ZONE_R = 8.0;
    private static final double WATER_HEAT_CAPACITY = 0.001163;
    private static final double TANK_LOSS_R = 900.0;

    private final HomeConfig cfg;
    private final HomeLayout layout;
    private final SplittableRandom weatherRnd;
    private final SplittableRandom planRnd;
    private final SplittableRandom occupancyRnd;
    private final SplittableRandom loadRnd;
    private final SplittableRandom userRnd;

    private final int zones;
    private final double[] resistance;
    private final double[] capacity;
    private final double[] temp;
    private final boolean[] occupied;
    private final int[] minutesSinceMotion;
    private final int[] windowSteps;
    private final int[] commands;
    private final int[] holdSteps;
    private final int[] acOffSteps;
    private double tank;

    private long step;
    private DayPlan plan;
    private double dayMean;
    private double anomaly;
    private double cloud;
    private double uncontrolledKw;
    private final List<ManualEvent> pendingEvents = new ArrayList<>();
    private double lastElectric;
    private double lastHeat;
    private double lastCost;
    private double lastDraw;

    public HomeSimulator(HomeConfig cfg, HomeLayout layout, long seed) {
        this.cfg = cfg;
        this.layout = layout;
        SplittableRandom root = new SplittableRandom(seed);
        weatherRnd = root.split();
        planRnd = root.split();
        occupancyRnd = root.split();
        loadRnd = root.split();
        userRnd = root.split();

        zones = layout.zoneCount();
        resistance = new double[zones];
        capacity = new double[zones];
        temp = new double[zones];
        occupied = new boolean[zones];
        minutesSinceMotion = new int[zones];
        windowSteps = new int[zones];
        for (int z = 0; z < zones; z++) {
            ZoneConfig zc = layout.zones.get(z);
            resistance[z] = zc.thermalResistance();
            capacity[z] = zc.heatCapacity();
            temp[z] = zc.initialTemp();
            minutesSinceMotion[z] = 600;
        }
        int k = layout.deviceCount();
        commands = new int[k];
        holdSteps = new int[k];
        acOffSteps = new int[zones];
        Arrays.fill(acOffSteps, 1000);
        for (DeviceSpec d : layout.devices) {
            commands[d.index()] = initialCommand(d);
        }
        tank = cfg.waterHeater().enabled() ? cfg.waterHeater().maxTemp() - 5 : 0;
        startDay(0);
        updateOccupancy();
        uncontrolledKw = sampleUncontrolled();
    }

    private int initialCommand(DeviceSpec d) {
        return switch (d.kind()) {
            case RADIATOR -> d.nearest(cfg.scenario().ecoTemp());
            case BLINDS -> d.size() - 1;
            case WATER_HEATER -> 1;
            default -> 0;
        };
    }

    public HomeLayout layout() {
        return layout;
    }

    public long step() {
        return step;
    }

    public int day() {
        return (int) (step / Observation.STEPS_PER_DAY);
    }

    private double hour() {
        return (step % Observation.STEPS_PER_DAY) * DT;
    }

    private void startDay(int day) {
        plan = new DayPlan(cfg, day, true, planRnd);
        ClimateConfig c = cfg.climate();
        anomaly = 0.7 * anomaly + gauss(weatherRnd) * c.weatherVariability() * Math.sqrt(1 - 0.49);
        dayMean = c.outdoorMean() + anomaly;
        cloud = Math.max(0, Math.min(1, c.cloudiness() + 0.3 * gauss(weatherRnd)));
    }

    // ---------------------------------------------------------------- внешние условия

    public double outdoorTemp(double hour) {
        return dayMean + cfg.climate().dailyAmplitude() * Math.cos(2 * Math.PI * (hour - 15) / 24);
    }

    private double solar(double hour) {
        ClimateConfig c = cfg.climate();
        if (hour <= c.sunrise() || hour >= c.sunset()) {
            return 0;
        }
        return Math.sin(Math.PI * (hour - c.sunrise()) / (c.sunset() - c.sunrise())) * (1 - 0.75 * cloud);
    }

    private double blindsPosition(int z) {
        int b = layout.blinds[z];
        return b < 0 ? 1.0 : layout.devices.get(b).values()[commands[b]];
    }

    private double daylightLux(int z, double hour) {
        double pos = blindsPosition(z);
        double transmission = pos <= 0 ? 0.05 : pos < 1 ? 0.5 : 1.0;
        return 700 * solar(hour) * layout.zones.get(z).windowArea() / 3.0 * transmission;
    }

    private double lux(int z, double hour) {
        int l = layout.light[z];
        double lamp = l < 0 ? 0 : layout.devices.get(l).values()[commands[l]] * layout.zones.get(z).lampLux();
        return daylightLux(z, hour) + lamp;
    }

    /** Истинное предпочтение жильцов по температуре в зоне (скрыто от системы управления). */
    public double truePreference(int z, double hour, int day) {
        Period period = Period.of(hour);
        double base = layout.zones.get(z).preference(period.ordinal());
        if ("PREFERENCE_SHIFT".equals(cfg.lifeEvent().type()) && cfg.lifeEvent().activeOn(day)
                && cfg.lifeEvent().affects(period)) {
            base += cfg.lifeEvent().magnitude();
        }
        return base;
    }

    private double sampleUncontrolled() {
        double load = cfg.energy().baseLoadKw() * (0.8 + 0.4 * loadRnd.nextDouble());
        int s = (int) (step % Observation.STEPS_PER_DAY);
        load += plan.cookingKw[s];
        double kettle = loadRnd.nextDouble();
        double h = hour();
        if (plan.isHome(h) && !plan.isAsleep(h) && kettle < cfg.energy().kettleProbability()) {
            load += 2.0;
        }
        return load;
    }

    private void updateOccupancy() {
        double h = hour();
        boolean home = plan.isHome(h);
        boolean asleep = plan.isAsleep(h);
        boolean resample = step % 3 == 0;
        int s = (int) (step % Observation.STEPS_PER_DAY);
        for (int z = 0; z < zones; z++) {
            double u = occupancyRnd.nextDouble();
            ZoneRole role = layout.zones.get(z).zoneRole();
            boolean occ;
            if (!home) {
                occ = false;
            } else if (asleep) {
                occ = role == ZoneRole.BEDROOM;
            } else if (role == ZoneRole.CORRIDOR) {
                occ = u < 0.12;
            } else if (!resample) {
                occ = occupied[z];
            } else {
                double p = switch (role) {
                    case LIVING -> 0.8;
                    case BEDROOM -> 0.15;
                    case OFFICE -> plan.remoteWork && h >= 9 && h < 18 ? 0.9 : 0.15;
                    case KITCHEN -> plan.cookingKw[s] > 0 ? 0.9 : 0.25;
                    default -> 0.1;
                };
                occ = u < p;
            }
            occupied[z] = occ;
            minutesSinceMotion[z] = occ ? 0 : Math.min(minutesSinceMotion[z] + Observation.STEP_MINUTES, 6000);
            if (windowSteps[z] > 0) {
                windowSteps[z]--;
            }
        }
        double w = occupancyRnd.nextDouble();
        double wLen = occupancyRnd.nextDouble();
        if (s == plan.windowStep && home && !asleep) {
            for (int z = 0; z < zones; z++) {
                ZoneRole role = layout.zones.get(z).zoneRole();
                if (role != ZoneRole.CORRIDOR && w < cfg.occupants().windowOpenProbability()) {
                    windowSteps[z] = 2 + (int) (wLen * 2);
                }
            }
        }
    }

    // ---------------------------------------------------------------- интерфейс «сброс – шаг»

    public Observation observe() {
        Observation o = new Observation();
        double h = hour();
        o.step = step;
        o.day = day();
        o.hour = h;
        o.workday = plan.workday;
        o.outdoorTemp = outdoorTemp(h);
        o.tariff = cfg.energy().tariff(h);
        o.heatPrice = cfg.energy().heatPrice();
        o.zoneTemp = temp.clone();
        o.zoneLux = new double[zones];
        o.windowOpen = new boolean[zones];
        for (int z = 0; z < zones; z++) {
            o.zoneLux[z] = lux(z, h);
            o.windowOpen[z] = windowSteps[z] > 0;
        }
        o.occupied = occupied.clone();
        o.minutesSinceMotion = minutesSinceMotion.clone();
        o.tankTemp = tank;
        o.uncontrolledKw = uncontrolledKw;
        o.commands = commands.clone();
        o.hold = new boolean[commands.length];
        for (int j = 0; j < commands.length; j++) {
            o.hold[j] = holdSteps[j] > 0;
        }
        o.acOffSteps = acOffSteps.clone();
        o.manualEvents = List.copyOf(pendingEvents);
        o.lastElectricKwh = lastElectric;
        o.lastHeatKwh = lastHeat;
        o.lastCost = lastCost;
        o.hotWaterDrawKwh = lastDraw;
        return o;
    }

    /**
     * Выполнить команды системы управления на интервале Δt. Команды устройств, находящихся под
     * ручным управлением, игнорируются.
     */
    public StepOutcome step(int[] proposed) {
        pendingEvents.clear();
        double h = hour();
        double tOut = outdoorTemp(h);
        double tariff = cfg.energy().tariff(h);
        boolean[] occupiedDuring = occupied.clone();
        int dayOfStep = day();

        for (int j = 0; j < commands.length; j++) {
            if (holdSteps[j] > 0) {
                holdSteps[j]--;
                continue;
            }
            DeviceSpec d = layout.devices.get(j);
            if (d.kind() == DeviceKind.AIR_CONDITIONER && commands[j] > 0 && proposed[j] == 0) {
                acOffSteps[d.zone()] = 0;
            }
            commands[j] = proposed[j];
        }
        for (int z = 0; z < zones; z++) {
            acOffSteps[z] = Math.min(acOffSteps[z] + 1, 1000);
        }

        double electric = uncontrolledKw;
        double controlledElectric = 0;
        double heat = 0;
        double[] next = new double[zones];
        double mean = 0;
        for (double t : temp) {
            mean += t;
        }
        for (int z = 0; z < zones; z++) {
            ZoneConfig zc = layout.zones.get(z);
            double tz = temp[z];
            double rEff = windowSteps[z] > 0 ? resistance[z] / 6 : resistance[z];
            double q = (tOut - tz) / rEff;
            if (zones > 1) {
                double others = (mean - tz) / (zones - 1);
                q += (others - tz) / INTER_ZONE_R;
            }
            int rad = layout.radiator[z];
            if (rad >= 0) {
                double sp = layout.devices.get(rad).values()[commands[rad]];
                double valve = clamp((sp + 0.5 - tz) / 1.0, 0, 1);
                double qh = valve * zc.radiatorKw();
                q += qh;
                if (zc.radiatorElectric()) {
                    controlledElectric += qh;
                } else {
                    heat += qh;
                }
            }
            int ac = layout.airConditioner[z];
            if (ac >= 0 && commands[ac] > 0) {
                double sp = layout.devices.get(ac).values()[commands[ac]];
                double frac = clamp((tz - sp + 0.5) / 1.0, 0, 1);
                q -= frac * zc.acCoolingKw();
                controlledElectric += Math.max(0.05, frac) * zc.acElectricKw();
            }
            int l = layout.light[z];
            if (l >= 0) {
                double lampKw = layout.devices.get(l).values()[commands[l]] * zc.lampKw();
                controlledElectric += lampKw;
                q += lampKw;
            }
            double pos = blindsPosition(z);
            double gain = pos <= 0 ? 0.15 : pos < 1 ? 0.55 : 1.0;
            q += solar(h) * zc.windowArea() * 0.35 * gain;
            if (occupiedDuring[z]) {
                q += 0.1;
            }
            next[z] = tz + DT / capacity[z] * q;
        }
        System.arraycopy(next, 0, temp, 0, zones);

        double dWater = 0;
        double draw = 0;
        WaterHeaterConfig wh = cfg.waterHeater();
        if (layout.waterHeater >= 0) {
            double cap = wh.tankLiters() * WATER_HEAT_CAPACITY;
            if (commands[layout.waterHeater] == 1 && tank < wh.maxTemp()) {
                controlledElectric += wh.powerKw();
                tank += wh.powerKw() * DT / cap;
            }
            tank -= (tank - 20) / TANK_LOSS_R * DT / cap;
            int s = (int) (step % Observation.STEPS_PER_DAY);
            draw = plan.drawKwh[s];
            if (draw > 0) {
                if (tank < wh.comfortTemp()) {
                    dWater = wh.comfortTemp() - tank;
                }
                tank = Math.max(10, tank - draw / cap);
            }
        }
        electric += controlledElectric;

        double dTemp = 0;
        double dLight = 0;
        for (int z = 0; z < zones; z++) {
            if (!occupiedDuring[z]) {
                continue;
            }
            if (layout.radiator[z] >= 0 || layout.airConditioner[z] >= 0) {
                double pref = truePreference(z, h, dayOfStep);
                dTemp += Math.max(0, Math.abs(temp[z] - pref) - 0.5) * DT;
            }
            if (!plan.isAsleep(h) && layout.light[z] >= 0) {
                double deficit = layout.zones.get(z).preferredLux() - lux(z, h);
                dLight += Math.max(0, deficit - 50) / 100.0 * DT;
            }
        }

        lastElectric = controlledElectric * DT;
        lastHeat = heat * DT;
        lastCost = lastElectric * tariff + lastHeat * cfg.energy().heatPrice();
        lastDraw = draw;
        double powerKw = uncontrolledKw;
        Observation snapshot = null;
        for (int j = 0; j < commands.length; j++) {
            if (snapshot == null) {
                snapshot = new Observation();
                snapshot.zoneTemp = temp;
                snapshot.tankTemp = tank;
            }
            powerKw += layout.nominalPower(j, commands[j], snapshot);
        }

        step++;
        if (step % Observation.STEPS_PER_DAY == 0) {
            startDay(day());
        }
        updateOccupancy();
        uncontrolledKw = sampleUncontrolled();
        int interventions = simulateUser(draw);

        double[] prefs = new double[zones];
        for (int z = 0; z < zones; z++) {
            prefs[z] = truePreference(z, h, dayOfStep);
        }
        return new StepOutcome(lastCost, lastElectric, lastHeat, dTemp, dLight, dWater, interventions, powerKw,
                temp.clone(), prefs, occupiedDuring, tOut, tank);
    }

    // ---------------------------------------------------------------- модель жильца

    private int simulateUser(double draw) {
        var o = cfg.occupants();
        double h = hour();
        boolean asleep = plan.isAsleep(h);
        int count = 0;
        for (int z = 0; z < zones; z++) {
            // одинаковое число обращений к генератору на каждом шаге
            double uTemp = userRnd.nextDouble();
            double noise = gauss(userRnd) * o.settingNoise();
            double uLight = userRnd.nextDouble();
            double luxNoise = gauss(userRnd) * 30;
            if (!occupied[z]) {
                continue;
            }
            ZoneConfig zc = layout.zones.get(z);
            double pref = truePreference(z, h, day());
            double e = temp[z] - pref;
            double excess = Math.abs(e) - o.interventionTolerance();
            if (excess > 0) {
                double p = Math.min(0.6, o.interventionRate() * excess) * (asleep ? 0.25 : 1.0);
                if (uTemp < p) {
                    count += temperatureIntervention(z, e, pref + noise);
                }
            }
            int l = layout.light[z];
            if (!asleep && l >= 0 && holdSteps[l] == 0) {
                double lx = lux(z, h);
                if (lx < zc.preferredLux() - 100 && uLight < 0.35) {
                    DeviceSpec d = layout.devices.get(l);
                    double need = (zc.preferredLux() - daylightLux(z, h)) / zc.lampLux();
                    int idx = d.size() - 1;
                    for (int k = 0; k < d.size(); k++) {
                        if (d.values()[k] >= need) {
                            idx = k;
                            break;
                        }
                    }
                    if (idx != commands[l]) {
                        setManual(l, idx, zc.preferredLux() + luxNoise);
                        count++;
                    }
                }
            }
        }
        int w = layout.waterHeater;
        if (w >= 0 && draw > 0 && holdSteps[w] == 0 && tank < cfg.waterHeater().comfortTemp() - 3
                && commands[w] == 0) {
            setManual(w, 1, cfg.waterHeater().comfortTemp());
            count++;
        }
        return count;
    }

    private int temperatureIntervention(int z, double error, double wanted) {
        int rad = layout.radiator[z];
        int ac = layout.airConditioner[z];
        if (error < 0) {
            if (rad >= 0 && holdSteps[rad] == 0) {
                DeviceSpec d = layout.devices.get(rad);
                int idx = d.nearest(wanted);
                if (idx != commands[rad]) {
                    setManual(rad, idx, wanted);
                    return 1;
                }
            } else if (ac >= 0 && holdSteps[ac] == 0 && commands[ac] > 0) {
                setManual(ac, 0, wanted);
                acOffSteps[z] = 0;
                return 1;
            }
        } else {
            if (ac >= 0 && holdSteps[ac] == 0) {
                DeviceSpec d = layout.devices.get(ac);
                int idx = Math.max(1, d.nearest(clamp(wanted - 1, HomeLayout.AC_MIN, HomeLayout.AC_MAX)));
                if (idx != commands[ac]) {
                    setManual(ac, idx, wanted);
                    return 1;
                }
            } else if (rad >= 0 && holdSteps[rad] == 0) {
                DeviceSpec d = layout.devices.get(rad);
                int idx = d.nearest(wanted);
                if (idx != commands[rad]) {
                    setManual(rad, idx, wanted);
                    return 1;
                }
            }
        }
        return 0;
    }

    private void setManual(int device, int command, double value) {
        commands[device] = command;
        holdSteps[device] = (int) Math.round(cfg.occupants().holdHours() * 12);
        pendingEvents.add(new ManualEvent(device, command, value, step));
    }

    private static double gauss(SplittableRandom rnd) {
        double u1 = Math.max(rnd.nextDouble(), 1e-12);
        double u2 = rnd.nextDouble();
        return Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
