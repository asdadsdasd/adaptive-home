package ru.vstu.adaptivehome.control;

import ru.vstu.adaptivehome.config.ClimateConfig;
import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.ScenarioConfig;
import ru.vstu.adaptivehome.config.ZoneConfig;
import ru.vstu.adaptivehome.config.ZoneRole;
import ru.vstu.adaptivehome.model.DeviceSpec;
import ru.vstu.adaptivehome.model.HomeLayout;
import ru.vstu.adaptivehome.model.Observation;

/**
 * Сценарное управление «событие — условие — действие», типичное для массовых платформ:
 * отопление по недельному расписанию, свет по датчику движения, шторы по восходу и закату,
 * кондиционер по порогу температуры, водонагреватель по встроенному термостату.
 * Служит базовым уровнем E_base и демонстратором для тёплого старта.
 */
public class ScenarioController implements Controller {

    protected final HomeLayout layout;
    protected final HomeConfig cfg;
    protected final ScenarioConfig sc;

    public ScenarioController(HomeLayout layout) {
        this.layout = layout;
        this.cfg = layout.config;
        this.sc = cfg.scenario();
    }

    @Override
    public String id() {
        return "SCENARIO";
    }

    @Override
    public String title() {
        return "Сценарное управление (ECA)";
    }

    /** Уставка отопления по расписанию сценария. */
    public double scheduledSetpoint(int zone, double hour, boolean workday) {
        boolean night = hour >= sc.nightStart() || hour < sc.morningStart();
        if (night) {
            return layout.zones.get(zone).zoneRole() == ZoneRole.BEDROOM ? sc.nightTemp() : sc.ecoTemp();
        }
        if (!workday) {
            return hour >= sc.weekendStart() ? sc.comfortTemp() : sc.ecoTemp();
        }
        boolean morning = hour < sc.morningEnd();
        boolean evening = hour >= sc.eveningStart();
        return morning || evening ? sc.comfortTemp() : sc.ecoTemp();
    }

    @Override
    public int[] decide(Observation obs) {
        int[] a = obs.commands.clone();
        for (int z = 0; z < layout.zoneCount(); z++) {
            int rad = layout.radiator[z];
            if (rad >= 0) {
                a[rad] = layout.devices.get(rad).nearest(radiatorSetpoint(z, obs));
            }
            int ac = layout.airConditioner[z];
            if (ac >= 0) {
                a[ac] = airConditioner(z, obs, a[ac]);
            }
            int l = layout.light[z];
            if (l >= 0) {
                a[l] = light(z, obs);
            }
            int b = layout.blinds[z];
            if (b >= 0) {
                ClimateConfig c = cfg.climate();
                boolean day = obs.hour >= Math.max(c.sunrise(), 7.0) && obs.hour < c.sunset();
                a[b] = day ? layout.devices.get(b).size() - 1 : 0;
            }
        }
        int w = layout.waterHeater;
        if (w >= 0) {
            if (obs.tankTemp < sc.waterOnTemp()) {
                a[w] = 1;
            } else if (obs.tankTemp > sc.waterOffTemp()) {
                a[w] = 0;
            }
        }
        return a;
    }

    protected double radiatorSetpoint(int zone, Observation obs) {
        return scheduledSetpoint(zone, obs.hour, obs.workday);
    }

    protected int airConditioner(int zone, Observation obs, int current) {
        DeviceSpec d = layout.devices.get(layout.airConditioner[zone]);
        if (obs.minutesSinceMotion[zone] > 30 || obs.windowOpen[zone]) {
            return 0;
        }
        if (obs.zoneTemp[zone] > sc.acOnTemp()) {
            return d.nearest(sc.acSetpoint());
        }
        return current;
    }

    protected int light(int zone, Observation obs) {
        ZoneConfig zc = layout.zones.get(zone);
        int l = layout.light[zone];
        DeviceSpec d = layout.devices.get(l);
        boolean awakeHours = obs.hour >= 6 && obs.hour < 23.5;
        if (!awakeHours || obs.minutesSinceMotion[zone] > 5) {
            return 0;
        }
        double daylight = obs.zoneLux[zone] - d.values()[obs.commands[l]] * zc.lampLux();
        return daylight < sc.lightLuxThreshold() ? d.size() - 1 : obs.commands[l];
    }
}
