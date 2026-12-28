package ru.vstu.adaptivehome.config;

/**
 * Параметры предлагаемого метода (глава 2) и флаги его компонентов для абляционного анализа.
 *
 * @param useShield            слой-щит и арбитр мощности
 * @param usePreferenceModel   уточнение предпочтений по ручным вмешательствам (фильтр Калмана)
 * @param useIdentification    онлайн-идентификация тепловой модели помещений рекуррентным МНК
 * @param useOccupancyForecast прогноз присутствия по накопленной статистике
 * @param useLagrange          подстройка веса дискомфорта λ по ограничению на суточный дискомфорт
 * @param horizonHours         горизонт прогноза H, ч
 * @param firstSegmentHours    длительность первого участка плана, ч (план из двух участков постоянной уставки)
 * @param priorResistance      паспортное (начальное) тепловое сопротивление ограждений зоны R₀, °C/кВт
 * @param priorCapacity        паспортная (начальная) теплоёмкость зоны C₀, кВт·ч/°C
 * @param rlsForgetting        коэффициент забывания рекуррентного МНК β
 * @param occupancyRate        скорость обучения модели присутствия α
 * @param discomfortLimit      допустимый суточный дискомфорт d, °C²·ч
 * @param lambdaInit           начальный вес дискомфорта λ₀, руб./(°C²·ч)
 * @param lambdaStep           шаг подстройки λ η
 * @param lambdaMax            верхняя граница λ
 * @param kappa                коэффициент зоны нечувствительности κ
 * @param sigmaV               СКО ручной уставки относительно истинного предпочтения σ_v, °C
 * @param sigma0               начальная неопределённость предпочтения σ₀, °C
 * @param processNoise         интенсивность шума процесса предпочтений ϑ, °C²/ч
 * @param switchThreshold      минимальный выигрыш критерия для смены команды, руб.
 * @param commonShare          доля общей для всех режимов неопределённости предпочтений ρ ∈ [0, 1); 0 — режимы
 *                             независимы; если не задана, принимается {@link #DEFAULT_COMMON_SHARE}
 */
public record MethodConfig(
        boolean useShield,
        boolean usePreferenceModel,
        boolean useIdentification,
        boolean useOccupancyForecast,
        boolean useLagrange,
        double horizonHours,
        double firstSegmentHours,
        double priorResistance,
        double priorCapacity,
        double rlsForgetting,
        double occupancyRate,
        double discomfortLimit,
        double lambdaInit,
        double lambdaStep,
        double lambdaMax,
        double kappa,
        double sigmaV,
        double sigma0,
        double processNoise,
        double switchThreshold,
        Double commonShare) {

    /** Значение ρ по умолчанию (раздел 2.3.3). */
    public static final double DEFAULT_COMMON_SHARE = 0.6;

    public MethodConfig {
        if (commonShare == null) {
            commonShare = DEFAULT_COMMON_SHARE;
        }
        if (!(commonShare >= 0 && commonShare < 1)) {
            throw new IllegalArgumentException("Доля общей неопределённости ρ должна быть в [0, 1): " + commonShare);
        }
    }

    public MethodConfig withComponents(boolean shield, boolean prefs, boolean identification, boolean occupancy,
                                       boolean lagrange) {
        return new MethodConfig(shield, prefs, identification, occupancy, lagrange, horizonHours,
                firstSegmentHours, priorResistance, priorCapacity, rlsForgetting, occupancyRate, discomfortLimit,
                lambdaInit, lambdaStep, lambdaMax, kappa, sigmaV, sigma0, processNoise, switchThreshold,
                commonShare);
    }

    public MethodConfig withCommonShare(double rho) {
        return new MethodConfig(useShield, usePreferenceModel, useIdentification, useOccupancyForecast, useLagrange,
                horizonHours, firstSegmentHours, priorResistance, priorCapacity, rlsForgetting, occupancyRate,
                discomfortLimit, lambdaInit, lambdaStep, lambdaMax, kappa, sigmaV, sigma0, processNoise,
                switchThreshold, rho);
    }
}
