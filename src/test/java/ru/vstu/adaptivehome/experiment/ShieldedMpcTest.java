package ru.vstu.adaptivehome.experiment;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.SimulationConfig;
import ru.vstu.adaptivehome.control.Controller;
import ru.vstu.adaptivehome.control.Shield;
import ru.vstu.adaptivehome.model.HomeLayout;
import ru.vstu.adaptivehome.model.Observation;
import ru.vstu.adaptivehome.sim.HomeSimulator;

import java.io.InputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** MPC со щитом: нарушений нет, а от классического MPC оно отличается только там, где сработал щит. */
class ShieldedMpcTest {

    private static HomeConfig preset(String file) throws Exception {
        try (InputStream in = ShieldedMpcTest.class.getResourceAsStream("/presets/" + file)) {
            return new ObjectMapper().readValue(in, HomeConfig.class).withSimulation(new SimulationConfig(5, 9));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"01-winter-base.json", "04-peak-load-tariff.json", "05-summer-cooling.json"})
    void shieldRemovesAllViolations(String file) throws Exception {
        HomeConfig cfg = preset(file);
        HomeLayout layout = new HomeLayout(cfg);
        Shield rules = new Shield(layout);
        int plain = 0;
        for (Strategy s : new Strategy[] {Strategy.MPC, Strategy.MPC_SHIELD}) {
            HomeSimulator sim = new HomeSimulator(cfg, layout, 9);
            Controller c = s.create(layout, cfg.method());
            int violations = 0;
            for (int i = 0; i < 5 * Observation.STEPS_PER_DAY; i++) {
                Observation obs = sim.observe();
                int[] a = c.decide(obs);
                violations += rules.check(obs, a).size();
                sim.step(a);
            }
            if (s == Strategy.MPC) {
                plain = violations;
            } else {
                assertEquals(0, violations);
            }
        }
        assertTrue(plain > 0, "без щита MPC должно нарушать ограничения");
    }

    @ParameterizedTest
    @ValueSource(strings = {"01-winter-base.json", "05-summer-cooling.json"})
    void decisionsMatchPlainMpcUntilShieldActs(String file) throws Exception {
        HomeConfig cfg = preset(file);
        HomeLayout layout = new HomeLayout(cfg);
        Shield rules = new Shield(layout);
        HomeSimulator sim = new HomeSimulator(cfg, layout, 9);
        Controller plain = Strategy.MPC.create(layout, cfg.method());
        Controller shielded = Strategy.MPC_SHIELD.create(layout, cfg.method());
        int same = 0;
        for (int i = 0; i < 5 * Observation.STEPS_PER_DAY; i++) {
            Observation obs = sim.observe();
            int[] a = plain.decide(obs);
            int[] b = shielded.decide(obs);
            if (rules.check(obs, a).isEmpty()) {
                assertArrayEquals(a, b, obs.clock());
                same++;
            }
            sim.step(a);
        }
        assertTrue(same > 0);
    }
}
