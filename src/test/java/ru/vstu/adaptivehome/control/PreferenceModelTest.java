package ru.vstu.adaptivehome.control;

import org.junit.jupiter.api.Test;
import ru.vstu.adaptivehome.config.MethodConfig;
import ru.vstu.adaptivehome.model.Period;

import java.util.Arrays;
import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PreferenceModelTest {

    private static PreferenceModel model(double processNoise, boolean frozen) {
        return model(processNoise, MethodConfig.DEFAULT_COMMON_SHARE, frozen);
    }

    private static PreferenceModel model(double processNoise, double rho, boolean frozen) {
        double[][] initial = new double[1][Period.MODES];
        Arrays.fill(initial[0], 21.0);
        return new PreferenceModel(initial, new double[] {300}, 2.0, 0.5, processNoise, rho, frozen);
    }

    @Test
    void singleObservationMatchesKalmanFormulas() {
        PreferenceModel m = model(0, false);
        // P_kk = σ0² = 4, σv² = 0,25: K_k = 4 / 4,25; для другого режима K_i = ρ·4 / 4,25
        PreferenceModel.Update u = m.observe(0, 4, 23.0, 0);
        double gain = 4 / 4.25;
        assertEquals(gain, u.gain(), 1e-12);
        assertEquals(21 + gain * 2, m.mean(0, 4), 1e-12);
        assertEquals(21 + MethodConfig.DEFAULT_COMMON_SHARE * gain * 2, m.mean(0, 0), 1e-12);
        assertEquals(Math.sqrt(4 - gain * 4), m.sigma(0, 4, 0), 1e-12);
    }

    @Test
    void correlatedModesShareTheShift() {
        PreferenceModel m = model(0, false);
        m.observe(0, 4, 22.5, 0);
        for (int k = 0; k < Period.MODES; k++) {
            assertTrue(m.mean(0, k) > 21.0, "режим " + k);
            assertTrue(m.sigma(0, k, 0) < 2.0, "режим " + k);
        }
        assertTrue(m.mean(0, 4) > m.mean(0, 0));
    }

    @Test
    void independentModesDoNotShareTheShift() {
        PreferenceModel m = model(0.01, 0, false);
        m.observe(0, 4, 23.0, 10);
        assertTrue(m.mean(0, 4) > 22.5);
        for (int k = 0; k < Period.MODES; k++) {
            if (k != 4) {
                assertEquals(21.0, m.mean(0, k), 0, "режим " + k);
                assertEquals(Math.sqrt(4 + 0.01 * 10), m.sigma(0, k, 10), 1e-12, "режим " + k);
            }
        }
    }

    @Test
    void estimateConvergesToTruePreference() {
        PreferenceModel m = model(0, false);
        SplittableRandom rnd = new SplittableRandom(1);
        for (int i = 0; i < 40; i++) {
            m.observe(0, 2, 22.4 + 0.3 * (rnd.nextDouble() - 0.5), i);
        }
        assertEquals(22.4, m.mean(0, 2), 0.1);
        assertTrue(m.sigma(0, 2, 40) < 0.1);
    }

    @Test
    void processNoiseRestoresUncertainty() {
        PreferenceModel m = model(0.01, false);
        m.observe(0, 0, 21.0, 0);
        double after = m.sigma(0, 0, 0);
        assertTrue(m.sigma(0, 0, 100) > after);
        assertEquals(Math.sqrt(after * after + 0.01 * 100), m.sigma(0, 0, 100), 1e-9);
    }

    @Test
    void frozenModelIgnoresInterventions() {
        PreferenceModel m = model(0.01, true);
        m.observe(0, 0, 25.0, 10);
        m.observeLux(0, 500);
        assertEquals(21.0, m.mean(0, 0), 0);
        assertEquals(300.0, m.luxMean(0), 0);
        assertEquals(2.0, m.sigma(0, 0, 100), 1e-12);
    }
}
