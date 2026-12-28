package ru.vstu.adaptivehome.model;

/**
 * Ручное вмешательство пользователя: команда устройству, отданная не системой управления.
 *
 * @param device  номер устройства
 * @param command индекс установленной команды
 * @param value   значение, выбранное пользователем (уставка, °C, или желаемая освещённость, лк)
 * @param step    шаг моделирования
 */
public record ManualEvent(int device, int command, double value, long step) {
}
