package ru.vstu.adaptivehome.config;

import java.util.ArrayList;
import java.util.List;

/**
 * Полное описание эксперимента: помещение, климат, жильцы, тарифы, событие смены режима жизни,
 * параметры метода и список сравниваемых стратегий. Пресеты хранятся в этом формате в JSON.
 */
public record HomeConfig(
        String id,
        String name,
        String description,
        List<String> tags,
        SimulationConfig simulation,
        ClimateConfig climate,
        List<ZoneConfig> zones,
        EnergyConfig energy,
        WaterHeaterConfig waterHeater,
        OccupantsConfig occupants,
        ScenarioConfig scenario,
        LifeEventConfig lifeEvent,
        MethodConfig method,
        List<String> strategies) {

    public boolean heatingSeason() {
        return "HEATING".equalsIgnoreCase(climate.season());
    }

    public HomeConfig withMethod(MethodConfig m) {
        return new HomeConfig(id, name, description, tags, simulation, climate, zones, energy, waterHeater,
                occupants, scenario, lifeEvent, m, strategies);
    }

    public HomeConfig withSimulation(SimulationConfig s) {
        return new HomeConfig(id, name, description, tags, s, climate, zones, energy, waterHeater,
                occupants, scenario, lifeEvent, method, strategies);
    }

    public HomeConfig withStrategies(List<String> s) {
        return new HomeConfig(id, name, description, tags, simulation, climate, zones, energy, waterHeater,
                occupants, scenario, lifeEvent, method, s);
    }

    public HomeConfig withLifeEvent(LifeEventConfig e) {
        return new HomeConfig(id, name, description, tags, simulation, climate, zones, energy, waterHeater,
                occupants, scenario, e, method, strategies);
    }

    public HomeConfig withIdentity(String newId, String newName) {
        return new HomeConfig(newId, newName, description, tags, simulation, climate, zones, energy, waterHeater,
                occupants, scenario, lifeEvent, method, strategies);
    }

    /** Проверка согласованности параметров; возвращает список ошибок на русском языке. */
    public List<String> validate() {
        List<String> errors = new ArrayList<>();
        if (name == null || name.isBlank()) {
            errors.add("Не задано название пресета");
        }
        if (simulation == null || climate == null || energy == null || waterHeater == null || occupants == null
                || scenario == null || lifeEvent == null || method == null) {
            errors.add("Не заполнены обязательные разделы конфигурации");
            return errors;
        }
        if (zones == null || zones.isEmpty()) {
            errors.add("Нужна хотя бы одна зона");
        } else if (zones.size() > 8) {
            errors.add("Поддерживается не более 8 зон");
        } else {
            for (ZoneConfig z : zones) {
                if (z.thermalResistance() <= 0 || z.heatCapacity() <= 0) {
                    errors.add("Зона «" + z.name() + "»: R и C должны быть положительными");
                }
                if (z.minTempUnoccupied() > z.minTempOccupied()) {
                    errors.add("Зона «" + z.name() + "»: минимум без людей выше минимума при людях");
                }
                if (!ZoneRole.isKnown(z.role())) {
                    errors.add("Зона «" + z.name() + "»: неизвестная роль " + z.role());
                }
            }
        }
        if (simulation.evalDays() < 2 || simulation.evalDays() > 365) {
            errors.add("Длительность оценки должна быть от 2 до 365 суток");
        }
        if (energy.maxPowerKw() <= 0) {
            errors.add("Лимит мощности ввода должен быть положительным");
        }
        if (!"NONE".equals(lifeEvent.type())
                && (lifeEvent.day() < 1 || lifeEvent.day() >= simulation.evalDays())) {
            errors.add("Сутки события смены режима должны попадать в интервал оценки");
        }
        if (method.horizonHours() < 0.5 || method.horizonHours() > 12
                || method.firstSegmentHours() <= 0 || method.firstSegmentHours() > method.horizonHours()) {
            errors.add("Горизонт прогноза должен быть от 0,5 до 12 ч, первый участок плана — не длиннее горизонта");
        }
        if (method.priorResistance() <= 0 || method.priorCapacity() <= 0) {
            errors.add("Паспортные R₀ и C₀ должны быть положительными");
        }
        if (method.rlsForgetting() <= 0.9 || method.rlsForgetting() > 1) {
            errors.add("Коэффициент забывания МНК должен быть в интервале (0,9; 1]");
        }
        if (strategies == null || strategies.isEmpty()) {
            errors.add("Не выбрано ни одной стратегии");
        }
        return errors;
    }
}
