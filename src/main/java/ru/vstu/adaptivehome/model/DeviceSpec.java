package ru.vstu.adaptivehome.model;

/**
 * Исполнительное устройство с конечным множеством команд A_j.
 *
 * @param index  номер устройства (ветви сети)
 * @param zone   номер зоны или −1 для устройств уровня квартиры
 * @param values числовое значение каждой команды: уставка °C, доля яркости, положение штор, 0/1
 * @param labels подписи команд для интерфейса и объяснений
 */
public record DeviceSpec(int index, String id, String name, DeviceKind kind, int zone, double[] values,
                         String[] labels) {

    public int size() {
        return values.length;
    }

    /** Индекс команды, значение которой ближе всего к заданному. */
    public int nearest(double value) {
        int best = 0;
        for (int i = 1; i < values.length; i++) {
            if (Math.abs(values[i] - value) < Math.abs(values[best] - value)) {
                best = i;
            }
        }
        return best;
    }
}
