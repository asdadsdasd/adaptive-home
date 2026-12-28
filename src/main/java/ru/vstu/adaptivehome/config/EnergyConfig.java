package ru.vstu.adaptivehome.config;

/**
 * @param maxPowerKw        лимит мощности электрического ввода P_max, кВт
 * @param dayTariff         дневной тариф на электроэнергию, руб./кВт·ч
 * @param nightTariff       ночной тариф, руб./кВт·ч
 * @param heatPrice         стоимость тепловой энергии водяного отопления, руб./кВт·ч
 * @param baseLoadKw        постоянная неуправляемая нагрузка, кВт
 * @param cookingPowerKw    максимальная мощность электроплиты, кВт
 * @param kettleProbability вероятность включения чайника на шаге, когда жильцы дома и бодрствуют
 */
public record EnergyConfig(double maxPowerKw, double dayTariff, double nightTariff, double nightStartHour,
                           double nightEndHour, double heatPrice, double baseLoadKw, double cookingPowerKw,
                           double kettleProbability) {

    public double tariff(double hour) {
        boolean night = nightStartHour > nightEndHour
                ? hour >= nightStartHour || hour < nightEndHour
                : hour >= nightStartHour && hour < nightEndHour;
        return night ? nightTariff : dayTariff;
    }
}
