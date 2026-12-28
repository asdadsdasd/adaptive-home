package ru.vstu.adaptivehome.control;

import ru.vstu.adaptivehome.model.Period;

/**
 * Контекстная модель предпочтений пользователя (раздел 2.3.3).
 *
 * <p>Для каждой зоны вектор предпочтительных температур в K контекстных режимах μ = (μ_1, …, μ_K) считается
 * нормальным N(μ̂, P). Ковариация P содержит общую для режимов составляющую ρ·σ²·11ᵀ (если человеку стало
 * холодно утром, вероятно, ему холодно и вечером) и индивидуальную (1 − ρ)·σ²·I. Ручное вмешательство v в режиме k —
 * зашумлённое наблюдение μ_k с дисперсией σ_v²; оценка уточняется векторным фильтром Калмана (формулы 15–17):
 * <pre>
 *   K = P·e_k / (P_kk + σ_v²),   μ̂ ← μ̂ + K·(v − μ̂_k),   P ← P − K·e_kᵀ·P.
 * </pre>
 * Между наблюдениями ковариация растёт на ϑ·Δτ·(ρ·11ᵀ + (1 − ρ)·I) (формула 18), что позволяет отслеживать
 * изменение предпочтений без отдельного детектора смены режима.
 */
public final class PreferenceModel {

    /** Результат обновления по одному наблюдению (для журнала и объяснений). */
    public record Update(int zone, int mode, double value, double priorMean, double priorSigma, double gain,
                         double posteriorMean, double posteriorSigma) {
    }

    private static final int K = Period.MODES;

    private final int zones;
    private final double sigmaV2;
    private final double processNoise;
    /** Доля общей для всех режимов составляющей неопределённости ρ. */
    private final double commonShare;
    private final double[][] mean;
    private final double[][][] cov;
    private final double[] lastHour;
    private final double[] luxMean;
    private final double[] luxVariance;
    private final boolean frozen;

    /**
     * @param initial начальные оценки μ_k по нормативам или уставкам сценариев, [зона][режим]
     * @param commonShare доля общей для режимов неопределённости ρ (0 — режимы независимы)
     * @param frozen  модель не уточняется (для абляционного анализа)
     */
    public PreferenceModel(double[][] initial, double[] initialLux, double sigma0, double sigmaV, double processNoise,
                           double commonShare, boolean frozen) {
        this.zones = initial.length;
        this.sigmaV2 = sigmaV * sigmaV;
        this.processNoise = processNoise;
        this.commonShare = commonShare;
        this.frozen = frozen;
        mean = new double[zones][K];
        cov = new double[zones][K][K];
        lastHour = new double[zones];
        luxMean = initialLux.clone();
        luxVariance = new double[zones];
        double s2 = sigma0 * sigma0;
        for (int z = 0; z < zones; z++) {
            for (int i = 0; i < K; i++) {
                mean[z][i] = initial[z][i];
                for (int j = 0; j < K; j++) {
                    cov[z][i][j] = structure(i, j) * s2;
                }
            }
            luxVariance[z] = 100 * 100;
        }
    }

    /** Структура ковариации: ρ вне диагонали, 1 на диагонали. */
    private double structure(int i, int j) {
        return i == j ? 1.0 : commonShare;
    }

    /** Приращение ковариации за время с последнего обновления зоны (шум процесса). */
    private double drift(int z, double nowHours) {
        return frozen ? 0 : processNoise * Math.max(0, nowHours - lastHour[z]);
    }

    public double mean(int zone, int mode) {
        return mean[zone][mode];
    }

    public double sigma(int zone, int mode, double nowHours) {
        return Math.sqrt(cov[zone][mode][mode] + drift(zone, nowHours));
    }

    public double luxMean(int zone) {
        return luxMean[zone];
    }

    public double luxSigma(int zone) {
        return Math.sqrt(luxVariance[zone]);
    }

    /** Формулы (15)–(18): обновление оценок всех режимов зоны по ручной уставке v в режиме k. */
    public Update observe(int zone, int mode, double v, double nowHours) {
        double prior = mean[zone][mode];
        double priorSigma = sigma(zone, mode, nowHours);
        if (frozen) {
            return new Update(zone, mode, v, prior, priorSigma, 0, prior, priorSigma);
        }
        double[][] p = cov[zone];
        double q = drift(zone, nowHours);
        for (int i = 0; i < K; i++) {
            for (int j = 0; j < K; j++) {
                p[i][j] += q * structure(i, j);
            }
        }
        lastHour[zone] = nowHours;
        double denom = p[mode][mode] + sigmaV2;
        double innovation = v - prior;
        double[] gain = new double[K];
        double[] row = p[mode].clone();
        for (int i = 0; i < K; i++) {
            gain[i] = p[i][mode] / denom;
            mean[zone][i] += gain[i] * innovation;
        }
        for (int i = 0; i < K; i++) {
            for (int j = 0; j < K; j++) {
                p[i][j] -= gain[i] * row[j];
            }
        }
        return new Update(zone, mode, v, prior, priorSigma, gain[mode], mean[zone][mode],
                Math.sqrt(p[mode][mode]));
    }

    public void observeLux(int zone, double v) {
        if (frozen) {
            return;
        }
        double noise = 50 * 50;
        double gain = luxVariance[zone] / (luxVariance[zone] + noise);
        luxMean[zone] += gain * (v - luxMean[zone]);
        luxVariance[zone] = Math.max((1 - gain) * luxVariance[zone], 30 * 30);
    }

    public int zones() {
        return zones;
    }
}
