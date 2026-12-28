package ru.vstu.adaptivehome.experiment;

import ru.vstu.adaptivehome.config.MethodConfig;
import ru.vstu.adaptivehome.control.AdaptiveController;
import ru.vstu.adaptivehome.control.Controller;
import ru.vstu.adaptivehome.control.LearningThermostatController;
import ru.vstu.adaptivehome.control.ScenarioController;
import ru.vstu.adaptivehome.model.HomeLayout;

/** Сравниваемые стратегии управления (раздел 2.3.11) и варианты абляционного анализа. */
public enum Strategy {
    SCENARIO("Сценарии ECA", "Расписания и правила «событие — условие — действие», настроенные пользователем", false, false),
    THERMOSTAT("Обучаемый термостат", "Запоминает ручные уставки в расписании, режим «нет дома» по датчикам движения", true, false),
    MPC("Классическое MPC", "Прогнозирующее управление по паспортной тепловой модели с уставками из расписания, без щита и адаптации", false, false),
    PROPOSED("Предлагаемый метод", "Прогнозирующее управление + идентификация модели (РМНК) + модель предпочтений + прогноз присутствия + λ + щит", true, false),
    PROPOSED_NO_SHIELD("Метод без щита", "Абляция: слой-щит и арбитр мощности отключены", true, true),
    PROPOSED_NO_PREFERENCES("Метод без модели предпочтений", "Абляция: оценки предпочтений не уточняются по вмешательствам", true, true),
    PROPOSED_NO_IDENTIFICATION("Метод без идентификации", "Абляция: тепловая модель с паспортными параметрами", true, true),
    PROPOSED_NO_OCCUPANCY("Метод без прогноза присутствия", "Абляция: учитывается только текущее присутствие", true, true),
    PROPOSED_NO_CORRELATION("Метод без связи режимов", "Абляция: режимы предпочтений независимы, ρ = 0", true, true),
    MPC_SHIELD("MPC со щитом", "Классическое MPC, команды которого проходят тот же слой-щит и арбитр мощности, что и у метода", false, false);

    private final String title;
    private final String description;
    private final boolean adaptive;
    private final boolean ablation;

    Strategy(String title, String description, boolean adaptive, boolean ablation) {
        this.title = title;
        this.description = description;
        this.adaptive = adaptive;
        this.ablation = ablation;
    }

    public String title() {
        return title;
    }

    public String description() {
        return description;
    }

    /** Стратегия подстраивается под пользователя в процессе работы. */
    public boolean adaptive() {
        return adaptive;
    }

    public boolean ablation() {
        return ablation;
    }

    public MethodConfig method(MethodConfig b) {
        return switch (this) {
            case PROPOSED_NO_SHIELD -> b.withComponents(false, b.usePreferenceModel(), b.useIdentification(),
                    b.useOccupancyForecast(), b.useLagrange());
            case PROPOSED_NO_PREFERENCES -> b.withComponents(b.useShield(), false, b.useIdentification(),
                    b.useOccupancyForecast(), b.useLagrange());
            case PROPOSED_NO_IDENTIFICATION -> b.withComponents(b.useShield(), b.usePreferenceModel(), false,
                    b.useOccupancyForecast(), b.useLagrange());
            case PROPOSED_NO_OCCUPANCY -> b.withComponents(b.useShield(), b.usePreferenceModel(),
                    b.useIdentification(), false, b.useLagrange());
            case PROPOSED_NO_CORRELATION -> b.withCommonShare(0);
            default -> b;
        };
    }

    /** Фабричный метод: создание стратегии управления по её типу. */
    public Controller create(HomeLayout layout, MethodConfig base) {
        return switch (this) {
            case SCENARIO -> new ScenarioController(layout);
            case THERMOSTAT -> new LearningThermostatController(layout);
            case MPC -> new AdaptiveController(name(), title, AdaptiveController.Variant.MPC, layout, base);
            case MPC_SHIELD -> new AdaptiveController(name(), title, AdaptiveController.Variant.MPC_SHIELD, layout, base);
            default -> new AdaptiveController(name(), title, AdaptiveController.Variant.PROPOSED, layout,
                    method(base));
        };
    }

    public static Strategy parse(String s) {
        return valueOf(s.trim().toUpperCase());
    }
}
