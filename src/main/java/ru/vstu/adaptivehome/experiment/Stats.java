package ru.vstu.adaptivehome.experiment;

import java.util.Arrays;

/**
 * Статистическая обработка серии повторений эксперимента: средние, стандартные отклонения, доверительные
 * интервалы и парные критерии значимости различий (t-критерий Стьюдента и критерий знаковых рангов Уилкоксона).
 */
public final class Stats {

    private Stats() {
    }

    public static double mean(double[] x) {
        double s = 0;
        for (double v : x) {
            s += v;
        }
        return x.length == 0 ? Double.NaN : s / x.length;
    }

    /** Выборочное стандартное отклонение (с делителем n − 1). */
    public static double sd(double[] x) {
        if (x.length < 2) {
            return 0;
        }
        double m = mean(x);
        double s = 0;
        for (double v : x) {
            s += (v - m) * (v - m);
        }
        return Math.sqrt(s / (x.length - 1));
    }

    /** Полуширина 95 % доверительного интервала среднего по распределению Стьюдента. */
    public static double ci95(double[] x) {
        if (x.length < 2) {
            return 0;
        }
        return tQuantile(0.975, x.length - 1) * sd(x) / Math.sqrt(x.length);
    }

    /**
     * Двусторонний парный t-критерий Стьюдента для разностей x − y.
     *
     * @return p-значение; 1, если разности тождественно равны нулю
     */
    public static double pairedT(double[] x, double[] y) {
        double[] d = diff(x, y);
        int n = d.length;
        if (n < 2) {
            return 1;
        }
        double m = mean(d);
        double s = sd(d);
        if (s == 0) {
            return m == 0 ? 1 : 0;
        }
        double t = m / (s / Math.sqrt(n));
        return 2 * (1 - tCdf(Math.abs(t), n - 1));
    }

    /**
     * Двусторонний критерий знаковых рангов Уилкоксона для парных выборок. Нулевые разности отбрасываются,
     * совпадающие модули разностей получают средний ранг; p-значение вычисляется точно, перебором
     * распределения суммы рангов при нулевой гипотезе.
     */
    public static double wilcoxon(double[] x, double[] y) {
        double[] d = Arrays.stream(diff(x, y)).filter(v -> v != 0).toArray();
        int n = d.length;
        if (n == 0) {
            return 1;
        }
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, (a, b) -> Double.compare(Math.abs(d[a]), Math.abs(d[b])));
        // удвоенные ранги — целые числа и при средних рангах связок
        int[] rank2 = new int[n];
        for (int i = 0; i < n; ) {
            int j = i;
            while (j + 1 < n && Math.abs(d[order[j + 1]]) == Math.abs(d[order[i]])) {
                j++;
            }
            for (int k = i; k <= j; k++) {
                rank2[order[k]] = i + j + 2;
            }
            i = j + 1;
        }
        int total = 0;
        int wPlus = 0;
        for (int i = 0; i < n; i++) {
            total += rank2[i];
            if (d[i] > 0) {
                wPlus += rank2[i];
            }
        }
        // число равновероятных наборов знаков с заданной суммой положительных рангов
        double[] count = new double[total + 1];
        count[0] = 1;
        for (int r : rank2) {
            for (int s = total; s >= r; s--) {
                count[s] += count[s - r];
            }
        }
        double all = Math.pow(2, n);
        double le = 0;
        double ge = 0;
        for (int s = 0; s <= total; s++) {
            if (s <= wPlus) {
                le += count[s];
            }
            if (s >= wPlus) {
                ge += count[s];
            }
        }
        return Math.min(1, 2 * Math.min(le, ge) / all);
    }

    /** Функция распределения Стьюдента с df степенями свободы. */
    public static double tCdf(double t, int df) {
        double x = df / (df + t * t);
        double tail = 0.5 * incompleteBeta(df / 2.0, 0.5, x);
        return t >= 0 ? 1 - tail : tail;
    }

    /** Квантиль распределения Стьюдента (бисекция по функции распределения). */
    public static double tQuantile(double p, int df) {
        double lo = -1e3;
        double hi = 1e3;
        for (int i = 0; i < 200; i++) {
            double mid = (lo + hi) / 2;
            if (tCdf(mid, df) < p) {
                lo = mid;
            } else {
                hi = mid;
            }
        }
        return (lo + hi) / 2;
    }

    private static double[] diff(double[] x, double[] y) {
        if (x.length != y.length) {
            throw new IllegalArgumentException("Выборки должны быть парными");
        }
        double[] d = new double[x.length];
        for (int i = 0; i < x.length; i++) {
            d[i] = x[i] - y[i];
        }
        return d;
    }

    /** Регуляризованная неполная бета-функция I_x(a, b) (цепная дробь Лентца). */
    static double incompleteBeta(double a, double b, double x) {
        if (x <= 0) {
            return 0;
        }
        if (x >= 1) {
            return 1;
        }
        double lnFront = lnGamma(a + b) - lnGamma(a) - lnGamma(b) + a * Math.log(x) + b * Math.log(1 - x);
        if (x > (a + 1) / (a + b + 2)) {
            return 1 - Math.exp(lnFront) * betaFraction(b, a, 1 - x) / b;
        }
        return Math.exp(lnFront) * betaFraction(a, b, x) / a;
    }

    private static double betaFraction(double a, double b, double x) {
        final double tiny = 1e-300;
        double c = 1;
        double d = 1 - (a + b) * x / (a + 1);
        d = 1 / (Math.abs(d) < tiny ? tiny : d);
        double h = d;
        for (int m = 1; m <= 300; m++) {
            int m2 = 2 * m;
            double num = m * (b - m) * x / ((a + m2 - 1) * (a + m2));
            d = 1 + num * d;
            d = 1 / (Math.abs(d) < tiny ? tiny : d);
            c = 1 + num / c;
            c = Math.abs(c) < tiny ? tiny : c;
            h *= d * c;
            num = -(a + m) * (a + b + m) * x / ((a + m2) * (a + m2 + 1));
            d = 1 + num * d;
            d = 1 / (Math.abs(d) < tiny ? tiny : d);
            c = 1 + num / c;
            c = Math.abs(c) < tiny ? tiny : c;
            double delta = d * c;
            h *= delta;
            if (Math.abs(delta - 1) < 1e-14) {
                break;
            }
        }
        return h;
    }

    /** Логарифм гамма-функции (приближение Ланцоша). */
    static double lnGamma(double z) {
        double[] g = {676.5203681218851, -1259.1392167224028, 771.32342877765313, -176.61502916214059,
                12.507343278686905, -0.13857109526572012, 9.9843695780195716e-6, 1.5056327351493116e-7};
        if (z < 0.5) {
            return Math.log(Math.PI / Math.abs(Math.sin(Math.PI * z))) - lnGamma(1 - z);
        }
        z -= 1;
        double x = 0.99999999999980993;
        for (int i = 0; i < g.length; i++) {
            x += g[i] / (z + i + 1);
        }
        double t = z + g.length - 0.5;
        return 0.5 * Math.log(2 * Math.PI) + (z + 0.5) * Math.log(t) - t + Math.log(x);
    }
}
