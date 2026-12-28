package ru.vstu.adaptivehome.control;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.model.HomeLayout;
import ru.vstu.adaptivehome.model.Observation;
import ru.vstu.adaptivehome.sim.HomeSimulator;

import java.io.InputStream;
import java.util.List;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Проверка утверждения 1: после щита и арбитра действие допустимо при любых входных командах. */
class ShieldTest {

    static HomeConfig preset(String file) throws Exception {
        try (InputStream in = ShieldTest.class.getResourceAsStream("/presets/" + file)) {
            return new ObjectMapper().readValue(in, HomeConfig.class);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"01-winter-base.json", "04-peak-load-tariff.json", "05-summer-cooling.json"})
    void projectedRandomActionsAreAlwaysSafe(String file) throws Exception {
        HomeConfig cfg = preset(file);
        HomeLayout layout = new HomeLayout(cfg);
        HomeSimulator sim = new HomeSimulator(cfg, layout, 11);
        Shield shield = new Shield(layout);
        SplittableRandom rnd = new SplittableRandom(5);
        int k = layout.deviceCount();
        int maxA = 0;
        for (int size : layout.actionSizes()) {
            maxA = Math.max(maxA, size);
        }
        int unsafeProposals = 0;
        for (int i = 0; i < 3 * Observation.STEPS_PER_DAY; i++) {
            Observation obs = sim.observe();
            int[] random = new int[k];
            for (int j = 0; j < k; j++) {
                random[j] = rnd.nextInt(layout.actionSizes()[j]);
            }
            if (!shield.check(obs, random).isEmpty()) {
                unsafeProposals++;
            }
            Shield.Evaluation ev = shield.evaluate(obs);
            int[] a = new int[k];
            for (int j = 0; j < k; j++) {
                a[j] = ev.allowed[j][random[j]] ? random[j] : firstAllowed(ev.allowed[j]);
            }
            float[] q = new float[k * maxA];
            for (int x = 0; x < q.length; x++) {
                q[x] = (float) rnd.nextDouble();
            }
            int[] safe = shield.project(obs, ev.allowed, a, q, maxA).action();
            List<Shield.Violation> v = shield.check(obs, safe);
            assertTrue(v.isEmpty(), () -> obs.clock() + ": " + v);
            sim.step(safe);
        }
        assertTrue(unsafeProposals > 0, "случайные команды должны нарушать ограничения без щита");
    }

    @ParameterizedTest
    @ValueSource(strings = {"01-winter-base.json", "05-summer-cooling.json"})
    void everyDeviceHasAnAllowedCommand(String file) throws Exception {
        HomeConfig cfg = preset(file);
        HomeLayout layout = new HomeLayout(cfg);
        HomeSimulator sim = new HomeSimulator(cfg, layout, 3);
        Shield shield = new Shield(layout);
        int[] keep = new int[layout.deviceCount()];
        for (int i = 0; i < Observation.STEPS_PER_DAY; i++) {
            Observation obs = sim.observe();
            Shield.Evaluation ev = shield.evaluate(obs);
            for (boolean[] allowed : ev.allowed) {
                assertTrue(firstAllowed(allowed) >= 0);
            }
            System.arraycopy(obs.commands, 0, keep, 0, keep.length);
            sim.step(keep);
        }
        assertEquals(Observation.STEPS_PER_DAY, sim.step());
    }

    private static int firstAllowed(boolean[] allowed) {
        for (int a = 0; a < allowed.length; a++) {
            if (allowed[a]) {
                return a;
            }
        }
        return -1;
    }
}
