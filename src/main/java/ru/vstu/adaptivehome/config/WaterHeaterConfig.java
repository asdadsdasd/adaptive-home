package ru.vstu.adaptivehome.config;

/**
 * Накопительный водонагреватель.
 *
 * @param comfortTemp   минимальная температура воды в баке, при которой разбор комфортен, °C
 * @param maxTemp       температура срабатывания встроенного термовыключателя, °C
 * @param morningUseKwh тепловая энергия утреннего разбора, кВт·ч
 */
public record WaterHeaterConfig(boolean enabled, double tankLiters, double powerKw, double comfortTemp,
                                double maxTemp, double morningUseKwh, double eveningUseKwh) {
}
