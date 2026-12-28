package ru.vstu.adaptivehome.config;

/**
 * Модель поведения жильцов (время в часах, например 7.5 = 07:30).
 *
 * @param interventionTolerance отклонение температуры от предпочтения, которое жилец терпит без вмешательства, °C
 * @param interventionRate      вероятность вмешательства за шаг на каждый градус сверх допуска
 * @param holdHours             сколько часов действует ручная установка, прежде чем система снова управляет устройством
 * @param settingNoise          СКО значения, выставляемого жильцом вручную, °C
 */
public record OccupantsConfig(int persons, double wakeTime, double sleepTime, double leaveTime, double returnTime,
                              double jitterMinutes, double weekendOutingProbability, double windowOpenProbability,
                              double interventionTolerance, double interventionRate, double holdHours,
                              double settingNoise) {
}
