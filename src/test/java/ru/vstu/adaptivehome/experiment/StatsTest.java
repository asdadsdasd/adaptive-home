package ru.vstu.adaptivehome.experiment;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StatsTest {

    private static final double[] ZERO6 = new double[6];

    @Test
    void studentDistributionMatchesTables() {
        assertEquals(2.776445, Stats.tQuantile(0.975, 4), 1e-5);
        assertEquals(2.262157, Stats.tQuantile(0.975, 9), 1e-5);
        assertEquals(0.963306, Stats.tCdf(2.0, 10), 1e-5);
        assertEquals(0.5, Stats.tCdf(0, 7), 1e-12);
    }

    @Test
    void meanSdAndConfidenceInterval() {
        double[] x = {1, 2, 3, 4, 5};
        assertEquals(3, Stats.mean(x), 1e-12);
        assertEquals(Math.sqrt(2.5), Stats.sd(x), 1e-12);
        assertEquals(2.776445 * Math.sqrt(2.5) / Math.sqrt(5), Stats.ci95(x), 1e-5);
    }

    @Test
    void pairedStudentTest() {
        // разности 1..5: t = 4,2426 при 4 степенях свободы
        double[] x = {1, 2, 3, 4, 5};
        assertEquals(0.013236, Stats.pairedT(x, new double[5]), 1e-5);
        assertEquals(1, Stats.pairedT(x, x), 0);
    }

    @Test
    void wilcoxonExactDistribution() {
        // все разности одного знака: p = 2 / 2^n
        assertEquals(2.0 / 64, Stats.wilcoxon(new double[]{1, 2, 3, 4, 5, 6}, ZERO6), 1e-12);
        assertEquals(2.0 / 32, Stats.wilcoxon(new double[]{1, 2, 3, 4, 5}, new double[5]), 1e-12);
        // W+ = 11 при n = 5: P(W+ >= 11) = 7/32
        assertEquals(14.0 / 32, Stats.wilcoxon(new double[]{1, 2, 3, -4, 5}, new double[5]), 1e-12);
        // связки и нулевые разности
        assertEquals(2.0 / 64, Stats.wilcoxon(new double[]{1, 1, 1, 1, 1, 1, 0}, new double[7]), 1e-12);
        assertEquals(1, Stats.wilcoxon(ZERO6, ZERO6), 0);
    }
}
