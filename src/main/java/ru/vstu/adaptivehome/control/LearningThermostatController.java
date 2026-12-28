package ru.vstu.adaptivehome.control;

import ru.vstu.adaptivehome.model.DeviceKind;
import ru.vstu.adaptivehome.model.DeviceSpec;
import ru.vstu.adaptivehome.model.HomeLayout;
import ru.vstu.adaptivehome.model.ManualEvent;
import ru.vstu.adaptivehome.model.Observation;

/**
 * Обучаемый термостат (аналог [26]): запоминает ручные уставки пользователя в недельном расписании
 * с шагом 30 минут и переходит в режим «нет дома», если датчики движения не срабатывают 30 минут.
 * Энергозатраты явно не оптимизирует; остальные устройства управляются сценариями.
 */
public final class LearningThermostatController extends ScenarioController {

    private static final int SLOTS = 48;
    private static final int LEARN_SLOTS = 4;

    private final double[][][] schedule;
    private final double[] acSetpoint;

    public LearningThermostatController(HomeLayout layout) {
        super(layout);
        int zones = layout.zoneCount();
        schedule = new double[zones][2][SLOTS];
        acSetpoint = new double[zones];
        for (int z = 0; z < zones; z++) {
            for (int dt = 0; dt < 2; dt++) {
                for (int s = 0; s < SLOTS; s++) {
                    schedule[z][dt][s] = scheduledSetpoint(z, s / 2.0 + 0.25, dt == 0);
                }
            }
            acSetpoint[z] = sc.acSetpoint();
        }
    }

    @Override
    public String id() {
        return "THERMOSTAT";
    }

    @Override
    public String title() {
        return "Обучаемый термостат";
    }

    @Override
    public int[] decide(Observation obs) {
        for (ManualEvent ev : obs.manualEvents) {
            DeviceSpec d = layout.devices.get(ev.device());
            if (d.kind() == DeviceKind.RADIATOR) {
                int slot = (int) (obs.hour * 2) % SLOTS;
                int dt = obs.workday ? 0 : 1;
                double v = d.values()[ev.command()];
                for (int k = 0; k < LEARN_SLOTS; k++) {
                    schedule[d.zone()][dt][(slot + k) % SLOTS] = v;
                }
            } else if (d.kind() == DeviceKind.AIR_CONDITIONER && ev.command() > 0) {
                acSetpoint[d.zone()] = d.values()[ev.command()];
            }
        }
        return super.decide(obs);
    }

    @Override
    protected double radiatorSetpoint(int zone, Observation obs) {
        if (obs.minutesSinceAnyMotion() >= 30 && !(obs.hour >= sc.nightStart() || obs.hour < sc.morningStart())) {
            return sc.ecoTemp() - 1;
        }
        return schedule[zone][obs.workday ? 0 : 1][(int) (obs.hour * 2) % SLOTS];
    }

    @Override
    protected int airConditioner(int zone, Observation obs, int current) {
        DeviceSpec d = layout.devices.get(layout.airConditioner[zone]);
        if (obs.minutesSinceMotion[zone] > 30 || obs.windowOpen[zone]) {
            return 0;
        }
        if (obs.zoneTemp[zone] > acSetpoint[zone] + 1.5) {
            return d.nearest(acSetpoint[zone]);
        }
        return current;
    }
}
