package ru.vstu.adaptivehome.config;

/**
 * @param season             HEATING — отопительный период, COOLING — период охлаждения
 * @param outdoorMean        средняя температура наружного воздуха, °C
 * @param dailyAmplitude     амплитуда суточного хода температуры, °C
 * @param weatherVariability СКО среднесуточной температуры от суток к суткам, °C
 * @param cloudiness         средняя облачность 0…1
 * @param sunrise            час восхода
 * @param sunset             час заката
 */
public record ClimateConfig(String season, double outdoorMean, double dailyAmplitude, double weatherVariability,
                            double cloudiness, double sunrise, double sunset) {
}
