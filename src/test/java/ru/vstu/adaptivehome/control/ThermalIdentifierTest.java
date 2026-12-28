package ru.vstu.adaptivehome.control;

import org.junit.jupiter.api.Test;

import java.util.SplittableRandom;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ThermalIdentifierTest {

    /** Модель 1R1C (19) с истинными параметрами, возбуждаемая случайными тепловыделениями и погодой. */
    private static ThermalIdentifier identify(double r, double c, double noise, boolean frozen) {
        ThermalIdentifier id = new ThermalIdentifier(25, 2, 0.5, 0.999, frozen);
        SplittableRandom rnd = new SplittableRandom(3);
        double t = 20;
        double dt = 5 / 60.0;
        for (int i = 0; i < 12 * 24 * 10; i++) {
            double hour = (i * dt) % 24;
            double tOut = -6 + 3 * Math.cos(2 * Math.PI * (hour - 15) / 24) + rnd.nextDouble();
            double q = rnd.nextDouble() < 0.5 ? 3 * rnd.nextDouble() : 0;
            double others = 20 + rnd.nextDouble();
            double rate = ((tOut - t) / r + q + (others - t) / 8) / c;
            double[] phi = ThermalIdentifier.regressors(t, tOut, q, others, 0);
            id.update(phi, rate + noise * (rnd.nextDouble() - 0.5));
            t += rate * dt;
        }
        return id;
    }

    @Test
    void recoversResistanceAndCapacity() {
        ThermalIdentifier id = identify(9, 4, 0, false);
        assertEquals(9, id.resistance(), 0.2);
        assertEquals(4, id.capacity(), 0.05);
        assertEquals(36, id.timeConstant(), 1.0);
    }

    @Test
    void toleratesMeasurementNoise() {
        ThermalIdentifier id = identify(20, 2.5, 0.2, false);
        assertEquals(20, id.resistance(), 2.0);
        assertEquals(2.5, id.capacity(), 0.15);
    }

    @Test
    void frozenModelKeepsPassportValues() {
        ThermalIdentifier id = identify(9, 4, 0, true);
        assertEquals(25, id.resistance(), 1e-9);
        assertEquals(2, id.capacity(), 1e-9);
        assertEquals(0, id.updates());
        assertTrue(id.takeRmse() > 0.1);
    }
}
