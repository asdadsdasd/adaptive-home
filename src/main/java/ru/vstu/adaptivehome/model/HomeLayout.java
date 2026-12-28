package ru.vstu.adaptivehome.model;

import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.ZoneConfig;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Состав устройств квартиры, построенный по конфигурации. Определяет пространство действий
 * A = A_1 × … × A_K (формула 2) и номинальную мощность команд для арбитра.
 */
public final class HomeLayout {

    public static final double RADIATOR_MIN = 16.0;
    public static final double RADIATOR_MAX = 26.0;
    public static final double RADIATOR_STEP = 0.5;
    public static final double AC_MIN = 18.0;
    public static final double AC_MAX = 26.0;

    public final HomeConfig config;
    public final List<ZoneConfig> zones;
    public final List<DeviceSpec> devices;
    public final int[] radiator;
    public final int[] airConditioner;
    public final int[] light;
    public final int[] blinds;
    public final int waterHeater;

    public HomeLayout(HomeConfig config) {
        this.config = config;
        this.zones = List.copyOf(config.zones());
        int z = zones.size();
        radiator = new int[z];
        airConditioner = new int[z];
        light = new int[z];
        blinds = new int[z];
        Arrays.fill(radiator, -1);
        Arrays.fill(airConditioner, -1);
        Arrays.fill(light, -1);
        Arrays.fill(blinds, -1);
        List<DeviceSpec> list = new ArrayList<>();
        boolean heating = config.heatingSeason();
        for (int i = 0; i < z; i++) {
            ZoneConfig zc = zones.get(i);
            if (zc.radiator() && heating) {
                radiator[i] = list.size();
                list.add(radiatorSpec(list.size(), zc, i));
            }
            if (zc.airConditioner() && !heating) {
                airConditioner[i] = list.size();
                list.add(acSpec(list.size(), zc, i));
            }
            if (zc.lampKw() > 0) {
                light[i] = list.size();
                list.add(new DeviceSpec(list.size(), zc.id() + ".light", "Светильник, " + lower(zc.name()),
                        DeviceKind.LIGHT, i, new double[] {0, 0.25, 0.5, 0.75, 1.0},
                        new String[] {"выкл", "25 %", "50 %", "75 %", "100 %"}));
            }
            if (zc.blinds()) {
                blinds[i] = list.size();
                list.add(new DeviceSpec(list.size(), zc.id() + ".blinds", "Шторы, " + lower(zc.name()),
                        DeviceKind.BLINDS, i, new double[] {0, 0.5, 1.0},
                        new String[] {"закрыты", "наполовину", "открыты"}));
            }
        }
        if (config.waterHeater().enabled()) {
            waterHeater = list.size();
            list.add(new DeviceSpec(list.size(), "water_heater", "Водонагреватель", DeviceKind.WATER_HEATER, -1,
                    new double[] {0, 1}, new String[] {"выкл", "вкл"}));
        } else {
            waterHeater = -1;
        }
        this.devices = List.copyOf(list);
    }

    private static String lower(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    private static DeviceSpec radiatorSpec(int index, ZoneConfig zc, int zone) {
        int n = (int) Math.round((RADIATOR_MAX - RADIATOR_MIN) / RADIATOR_STEP) + 1;
        double[] v = new double[n];
        String[] l = new String[n];
        for (int k = 0; k < n; k++) {
            v[k] = RADIATOR_MIN + k * RADIATOR_STEP;
            l[k] = String.format(Locale.ROOT, "%.1f °C", v[k]).replace('.', ',');
        }
        String title = zc.radiatorElectric() ? "Электрорадиатор, " : "Термоголовка радиатора, ";
        return new DeviceSpec(index, zc.id() + ".radiator", title + lower(zc.name()), DeviceKind.RADIATOR, zone, v, l);
    }

    private static DeviceSpec acSpec(int index, ZoneConfig zc, int zone) {
        int n = (int) Math.round(AC_MAX - AC_MIN) + 2;
        double[] v = new double[n];
        String[] l = new String[n];
        v[0] = 0;
        l[0] = "выкл";
        for (int k = 1; k < n; k++) {
            v[k] = AC_MIN + (k - 1);
            l[k] = String.format(Locale.ROOT, "охл. %.0f °C", v[k]);
        }
        return new DeviceSpec(index, zc.id() + ".ac", "Кондиционер, " + lower(zc.name()), DeviceKind.AIR_CONDITIONER,
                zone, v, l);
    }

    public int deviceCount() {
        return devices.size();
    }

    public int zoneCount() {
        return zones.size();
    }

    public int[] actionSizes() {
        int[] s = new int[devices.size()];
        for (int j = 0; j < s.length; j++) {
            s[j] = devices.get(j).size();
        }
        return s;
    }

    /** Мощность совместного пространства действий Π|A_j|. */
    public double jointActionCount() {
        double p = 1;
        for (DeviceSpec d : devices) {
            p *= d.size();
        }
        return p;
    }

    /**
     * Номинальная электрическая мощность команды (кВт), используемая в ограничении (8) и арбитром.
     * Для водяных радиаторов электрическая мощность равна нулю.
     */
    public double nominalPower(int device, int command, Observation obs) {
        DeviceSpec d = devices.get(device);
        double v = d.values()[command];
        return switch (d.kind()) {
            case RADIATOR -> {
                ZoneConfig zc = zones.get(d.zone());
                yield zc.radiatorElectric() && v > obs.zoneTemp[d.zone()] - 0.5 ? zc.radiatorKw() : 0.0;
            }
            case AIR_CONDITIONER -> command > 0 ? zones.get(d.zone()).acElectricKw() : 0.0;
            case LIGHT -> zones.get(d.zone()).lampKw() * v;
            case BLINDS -> 0.0;
            case WATER_HEATER -> v > 0 && obs.tankTemp < config.waterHeater().maxTemp()
                    ? config.waterHeater().powerKw() : 0.0;
        };
    }

    public double totalPower(int[] commands, Observation obs) {
        double p = obs.uncontrolledKw;
        for (int j = 0; j < commands.length; j++) {
            p += nominalPower(j, commands[j], obs);
        }
        return p;
    }
}
