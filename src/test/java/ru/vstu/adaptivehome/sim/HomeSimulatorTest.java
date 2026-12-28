package ru.vstu.adaptivehome.sim;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.LifeEventConfig;
import ru.vstu.adaptivehome.config.MethodConfig;
import ru.vstu.adaptivehome.control.ScenarioController;
import ru.vstu.adaptivehome.model.HomeLayout;
import ru.vstu.adaptivehome.model.Observation;
import ru.vstu.adaptivehome.model.Period;

import java.io.InputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HomeSimulatorTest {

    private static HomeConfig preset(String file) throws Exception {
        try (InputStream in = HomeSimulatorTest.class.getResourceAsStream("/presets/" + file)) {
            return new ObjectMapper().readValue(in, HomeConfig.class);
        }
    }

    private static int[] constant(HomeLayout layout, double setpoint) {
        int[] a = new int[layout.deviceCount()];
        for (int z = 0; z < layout.zoneCount(); z++) {
            if (layout.radiator[z] >= 0) {
                a[layout.radiator[z]] = layout.devices.get(layout.radiator[z]).nearest(setpoint);
            }
        }
        return a;
    }

    private static double[] run(HomeConfig cfg, long seed, double setpoint, double[] outdoor) {
        HomeLayout layout = new HomeLayout(cfg);
        HomeSimulator sim = new HomeSimulator(cfg, layout, seed);
        int[] a = constant(layout, setpoint);
        double cost = 0;
        double heat = 0;
        int n = 2 * Observation.STEPS_PER_DAY;
        for (int i = 0; i < n; i++) {
            Observation o = sim.observe();
            outdoor[i] = o.outdoorTemp;
            StepOutcome out = sim.step(a);
            cost += out.cost();
            heat += out.heatKwh();
        }
        return new double[] {cost, heat};
    }

    @Test
    void sameSeedAndActionsReproduceTrajectory() throws Exception {
        HomeConfig cfg = preset("01-winter-base.json");
        double[] o1 = new double[2 * Observation.STEPS_PER_DAY];
        double[] o2 = new double[o1.length];
        assertArrayEquals(run(cfg, 9, 21, o1), run(cfg, 9, 21, o2), 0);
        assertArrayEquals(o1, o2, 0);
    }

    @Test
    void exogenousProcessesDoNotDependOnControl() throws Exception {
        // общие случайные числа: погода одинакова при любом управлении
        HomeConfig cfg = preset("01-winter-base.json");
        double[] cold = new double[2 * Observation.STEPS_PER_DAY];
        double[] warm = new double[cold.length];
        double[] a = run(cfg, 4, 16, cold);
        double[] b = run(cfg, 4, 24, warm);
        assertArrayEquals(cold, warm, 0);
        assertTrue(b[1] > a[1], "при высокой уставке тепла расходуется больше");
        assertTrue(b[0] > a[0]);
    }

    private static HomeConfig withEvent(HomeConfig c, LifeEventConfig ev) {
        return new HomeConfig(c.id(), c.name(), c.description(), c.tags(), c.simulation(), c.climate(), c.zones(),
                c.energy(), c.waterHeater(), c.occupants(), c.scenario(), ev, c.method(), c.strategies());
    }

    @Test
    void preferenceShiftCanBeLimitedToPeriod() throws Exception {
        HomeConfig base = preset("01-winter-base.json");
        HomeLayout layout = new HomeLayout(base);
        HomeSimulator none = new HomeSimulator(base, layout, 1);
        HomeSimulator evening = new HomeSimulator(withEvent(base, new LifeEventConfig("PREFERENCE_SHIFT", 5, 1.5, 0,
                List.of(Period.EVENING))), layout, 1);
        HomeSimulator all = new HomeSimulator(withEvent(base, new LifeEventConfig("PREFERENCE_SHIFT", 5, 1.5, 0)),
                layout, 1);
        for (double hour : new double[] {8, 13, 20, 2}) {
            double p = none.truePreference(0, hour, 5);
            assertEquals(p, evening.truePreference(0, hour, 4), 0);
            assertEquals(p + (hour == 20 ? 1.5 : 0), evening.truePreference(0, hour, 5), 1e-12);
            assertEquals(p + 1.5, all.truePreference(0, hour, 5), 1e-12);
        }
    }

    @Test
    void presetsWithoutNewFieldsKeepDefaults() throws Exception {
        HomeConfig cfg = preset("03-winter-preference-shift.json");
        assertEquals(MethodConfig.DEFAULT_COMMON_SHARE, cfg.method().commonShare(), 0);
        assertTrue(cfg.lifeEvent().affects(Period.NIGHT));
    }

    @Test
    void temperatureFollowsSetpointWithinRadiatorCapacity() throws Exception {
        HomeConfig cfg = preset("01-winter-base.json");
        HomeLayout layout = new HomeLayout(cfg);
        HomeSimulator sim = new HomeSimulator(cfg, layout, 2);
        ScenarioController sc = new ScenarioController(layout);
        int[] a = constant(layout, 22);
        Observation o = null;
        for (int i = 0; i < Observation.STEPS_PER_DAY; i++) {
            o = sim.observe();
            int[] cmd = sc.decide(o);
            for (int z = 0; z < layout.zoneCount(); z++) {
                if (layout.radiator[z] >= 0) {
                    cmd[layout.radiator[z]] = a[layout.radiator[z]];
                }
            }
            sim.step(cmd);
        }
        o = sim.observe();
        assertEquals(22, o.zoneTemp[0], 1.0);
    }
}
