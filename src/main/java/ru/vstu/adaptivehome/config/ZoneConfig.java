package ru.vstu.adaptivehome.config;

/**
 * Зона (комната) с тепловой моделью 1R1C (формула 19) и набором устройств.
 *
 * @param role              значение {@link ZoneRole}: определяет, когда в зоне бывают люди
 * @param thermalResistance R, K/кВт
 * @param heatCapacity      C, кВт·ч/K
 * @param radiatorElectric  радиатор электрический (учитывается в лимите мощности) или водяной (тепло по тарифу)
 * @param minTempOccupied   жёсткое ограничение: минимальная уставка при присутствии людей, °C
 * @param minTempUnoccupied жёсткое ограничение: минимальная уставка без людей, °C
 * @param prefMorning       истинное предпочтение жильцов утром, °C (системе управления неизвестно)
 * @param preferredLux      истинное предпочтение по освещённости, лк
 */
public record ZoneConfig(
        String id,
        String name,
        String role,
        double area,
        double thermalResistance,
        double heatCapacity,
        double initialTemp,
        boolean radiator,
        boolean radiatorElectric,
        double radiatorKw,
        boolean airConditioner,
        double acCoolingKw,
        double acElectricKw,
        boolean blinds,
        double windowArea,
        double lampKw,
        double lampLux,
        double minTempOccupied,
        double minTempUnoccupied,
        double prefMorning,
        double prefDay,
        double prefEvening,
        double prefNight,
        double preferredLux) {

    /** Истинное предпочтение для периода суток (0 — утро, 1 — день, 2 — вечер, 3 — ночь). */
    public double preference(int period) {
        return switch (period) {
            case 0 -> prefMorning;
            case 1 -> prefDay;
            case 2 -> prefEvening;
            default -> prefNight;
        };
    }

    public ZoneRole zoneRole() {
        return ZoneRole.valueOf(role);
    }
}
