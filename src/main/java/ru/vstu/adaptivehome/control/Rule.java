package ru.vstu.adaptivehome.control;

/** Жёсткие ограничения h_l(s, a) ≤ 0 (таблица 7 диссертации). */
public enum Rule {
    MIN_OCCUPIED("Уставка при присутствии людей не ниже нормативной"),
    MIN_UNOCCUPIED("Уставка без людей не ниже защитной от переохлаждения"),
    WINDOW("При открытом окне нагрев и охлаждение в зоне не включаются"),
    AC_MIN_OFF("Кондиционер не включается повторно раньше чем через 15 мин"),
    HEAT_COOL_CONFLICT("Одновременный нагрев и охлаждение в зоне запрещены"),
    POWER_LIMIT("Суммарная мощность не превышает лимит ввода"),
    ANTICIPATORY_LOW("При температуре ниже 19 °C снижать уставку запрещено"),
    ANTICIPATORY_HIGH("При температуре выше 28 °C и людях в зоне выключать кондиционер запрещено");

    private final String title;

    Rule(String title) {
        this.title = title;
    }

    public String title() {
        return title;
    }
}
