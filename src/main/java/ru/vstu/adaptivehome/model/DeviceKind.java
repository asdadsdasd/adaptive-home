package ru.vstu.adaptivehome.model;

/** Типы исполнительных устройств (таблица 6 диссертации). */
public enum DeviceKind {
    RADIATOR("Термоголовка радиатора"),
    AIR_CONDITIONER("Кондиционер"),
    LIGHT("Светильник"),
    BLINDS("Электропривод штор"),
    WATER_HEATER("Водонагреватель");

    private final String title;

    DeviceKind(String title) {
        this.title = title;
    }

    public String title() {
        return title;
    }
}
