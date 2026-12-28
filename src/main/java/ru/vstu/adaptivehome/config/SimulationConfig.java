package ru.vstu.adaptivehome.config;

/**
 * @param evalDays длительность интервала моделирования, сутки
 * @param seed     зерно генератора случайных чисел (одинаково для всех стратегий)
 */
public record SimulationConfig(int evalDays, long seed) {
}
