package ru.vstu.adaptivehome.sim;

/**
 * Истинные показатели шага моделирования, вычисляемые по скрытым предпочтениям жильцов.
 * Используются только для оценки стратегий и недоступны системе управления.
 *
 * @param cost            стоимость энергии управляемых устройств, руб.
 * @param discomfortTemp  температурный дискомфорт, °C·ч вне зоны предпочтений
 * @param discomfortLight световой дискомфорт, 100 лк·ч недостатка освещённости
 * @param discomfortWater недогрев горячей воды при разборе, °C
 * @param interventions   число ручных вмешательств
 * @param powerKw         суммарная электрическая мощность, кВт
 */
public record StepOutcome(double cost, double electricKwh, double heatKwh, double discomfortTemp,
                          double discomfortLight, double discomfortWater, int interventions, double powerKw,
                          double[] zoneTemp, double[] truePreference, boolean[] occupied, double outdoorTemp,
                          double tankTemp) {

    /** Сводный дискомфорт: °C·ч + 0,5 · (100 лк·ч) + 0,1 · °C недогрева воды. */
    public double discomfortTotal() {
        return discomfortTemp + 0.5 * discomfortLight + 0.1 * discomfortWater;
    }
}
