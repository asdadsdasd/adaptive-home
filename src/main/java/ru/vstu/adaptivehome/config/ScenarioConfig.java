package ru.vstu.adaptivehome.config;

/**
 * Существующие сценарии пользователя (автоматизации «событие — условие — действие»).
 * Используются как базовая стратегия сравнения и как демонстрации для тёплого старта.
 */
public record ScenarioConfig(double comfortTemp, double ecoTemp, double nightTemp, double morningStart,
                             double morningEnd, double eveningStart, double nightStart, double weekendStart,
                             double lightLuxThreshold, double acOnTemp, double acSetpoint, double waterOnTemp,
                             double waterOffTemp) {
}
