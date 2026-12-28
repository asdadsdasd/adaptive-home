package ru.vstu.adaptivehome.control;

/**
 * Онлайн-идентификация тепловой модели зоны рекуррентным методом наименьших квадратов (раздел 2.3.4).
 *
 * <p>Модель 1R1C (формула 19), записанная в регрессионной форме относительно скорости изменения температуры:
 * <pre>
 *   (T_{t+1} − T_t) / Δt = θ₁·(T_out − T) + θ₂·Q + θ₃·(T̄_др − T) + θ₄·S + θ₅,
 * </pre>
 * где Q — тепловая мощность прибора, кВт; T̄_др — средняя температура соседних зон; S — относительная
 * интенсивность солнечной радиации. Физический смысл коэффициентов: θ₁ = 1/(RC), θ₂ = 1/C,
 * θ₃ = 1/(R_вн·C), θ₄ — солнечные теплопоступления, θ₅ — внутренние теплопоступления.
 *
 * <p>Начальные значения берутся из паспортных (типовых) R₀, C₀; оценка уточняется с коэффициентом
 * забывания β, что позволяет отслеживать медленные изменения (например, утепление или проветривание).
 */
public final class ThermalIdentifier {

    public static final int N = 5;
    private static final double INTER_ZONE_R0 = 8.0;
    private static final double[] MIN = {0.002, 0.05, 0.0, 0.0, -1.0};
    private static final double[] MAX = {0.3, 3.0, 0.5, 3.0, 1.0};

    private final double[] theta = new double[N];
    private final double[][] p = new double[N][N];
    private final double[] p0 = new double[N];
    private final double forgetting;
    private final boolean frozen;
    private long updates;
    private double errorSum;
    private long errorCount;

    /**
     * @param r0          паспортное сопротивление, °C/кВт
     * @param c0          паспортная теплоёмкость, кВт·ч/°C
     * @param solarGainKw теплопоступления от солнца при S = 1 по паспорту остекления, кВт
     * @param frozen      параметры не уточняются (модель с фиксированными паспортными параметрами)
     */
    public ThermalIdentifier(double r0, double c0, double solarGainKw, double forgetting, boolean frozen) {
        this.forgetting = forgetting;
        this.frozen = frozen;
        theta[0] = 1 / (r0 * c0);
        theta[1] = 1 / c0;
        theta[2] = 1 / (INTER_ZONE_R0 * c0);
        theta[3] = solarGainKw / c0;
        theta[4] = 0;
        // начальная ковариация отражает неопределённость паспортных значений (около ±50 %)
        p0[0] = sq(0.5 * theta[0]);
        p0[1] = sq(0.5 * theta[1]);
        p0[2] = sq(0.5 * theta[2]);
        p0[3] = sq(0.5 * theta[3] + 0.05);
        p0[4] = sq(0.05);
        for (int i = 0; i < N; i++) {
            p[i][i] = p0[i];
        }
    }

    /** Вектор регрессоров φ. */
    public static double[] regressors(double t, double tOut, double q, double tOthers, double solar) {
        return new double[] {tOut - t, q, tOthers - t, solar, 1.0};
    }

    /** Прогноз скорости изменения температуры, °C/ч. */
    public double rate(double[] phi) {
        double r = 0;
        for (int i = 0; i < N; i++) {
            r += theta[i] * phi[i];
        }
        return r;
    }

    /** Быстрый прогноз без создания массива (используется при переборе планов). */
    public double rate(double t, double tOut, double q, double tOthers, double solar) {
        return theta[0] * (tOut - t) + theta[1] * q + theta[2] * (tOthers - t) + theta[3] * solar + theta[4];
    }

    /**
     * Шаг рекуррентного МНК (формулы 20–21): K = Pφ / (β + φᵀPφ), θ ← θ + K·(y − φᵀθ), P ← (P − KφᵀP) / β.
     *
     * @param y измеренная скорость изменения температуры, °C/ч
     */
    public void update(double[] phi, double y) {
        double err = y - rate(phi);
        errorSum += err * err;
        errorCount++;
        if (frozen) {
            return;
        }
        double[] pphi = new double[N];
        double denom = forgetting;
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < N; j++) {
                pphi[i] += p[i][j] * phi[j];
            }
            denom += phi[i] * pphi[i];
        }
        double[] k = new double[N];
        for (int i = 0; i < N; i++) {
            k[i] = pphi[i] / denom;
            theta[i] = clamp(theta[i] + k[i] * err, MIN[i], MAX[i]);
        }
        double trace = 0;
        for (int i = 0; i < N; i++) {
            for (int j = 0; j < N; j++) {
                p[i][j] = (p[i][j] - k[i] * pphi[j]) / forgetting;
            }
            trace += p[i][i];
        }
        // защита от «раздувания» ковариации при слабом возбуждении: след не превышает начального
        double trace0 = 0;
        for (double v : p0) {
            trace0 += v;
        }
        if (trace > trace0) {
            double s = trace0 / trace;
            for (int i = 0; i < N; i++) {
                for (int j = 0; j < N; j++) {
                    p[i][j] *= s;
                }
            }
        }
        updates++;
    }

    /** Оценка теплового сопротивления R = θ₂ / θ₁, °C/кВт. */
    public double resistance() {
        return theta[1] / theta[0];
    }

    /** Оценка теплоёмкости C = 1 / θ₂, кВт·ч/°C. */
    public double capacity() {
        return 1 / theta[1];
    }

    /** Постоянная времени τ = RC, ч. */
    public double timeConstant() {
        return 1 / theta[0];
    }

    public double[] theta() {
        return theta.clone();
    }

    public long updates() {
        return updates;
    }

    /** Среднеквадратичная ошибка прогноза скорости с момента предыдущего вызова, °C/ч; счётчик сбрасывается. */
    public double takeRmse() {
        double v = errorCount == 0 ? 0 : Math.sqrt(errorSum / errorCount);
        errorSum = 0;
        errorCount = 0;
        return v;
    }

    private static double sq(double v) {
        return v * v;
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
