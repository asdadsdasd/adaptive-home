package ru.vstu.adaptivehome.sim;

import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.LifeEventConfig;
import ru.vstu.adaptivehome.config.OccupantsConfig;
import ru.vstu.adaptivehome.model.Observation;

import java.util.SplittableRandom;

/**
 * Распорядок жильцов на сутки: подъём, уход и возвращение, прогулки, приготовление пищи, разбор горячей воды.
 * Формируется генератором поведения жильцов с учётом события смены режима жизни.
 */
final class DayPlan {

    final boolean workday;
    final boolean away;
    final boolean remoteWork;
    final double wake;
    final double sleep;
    final double leave;
    final double ret;
    final double outingStart;
    final double outingEnd;
    final double[] cookingKw = new double[Observation.STEPS_PER_DAY];
    final double[] drawKwh = new double[Observation.STEPS_PER_DAY];
    final int windowStep;

    DayPlan(HomeConfig cfg, int day, boolean applyEvents, SplittableRandom rnd) {
        OccupantsConfig o = cfg.occupants();
        LifeEventConfig ev = cfg.lifeEvent();
        boolean active = applyEvents && ev.activeOn(day);
        workday = day % 7 < 5;
        double jitter = o.jitterMinutes() / 60.0;
        double late = active && "LATE_SCHEDULE".equals(ev.type()) ? ev.magnitude() : 0;
        remoteWork = active && "REMOTE_WORK".equals(ev.type()) && workday;
        away = active && "VACATION".equals(ev.type());

        // случайные величины берутся всегда в одном порядке, чтобы последовательности не зависели от ветвлений
        double jWake = gauss(rnd) * jitter;
        double jSleep = gauss(rnd) * jitter;
        double jLeave = gauss(rnd) * jitter;
        double jRet = gauss(rnd) * jitter;
        double outingDraw = rnd.nextDouble();
        double outingStartDraw = 10 + rnd.nextDouble() * 4;
        double outingLenDraw = 2 + rnd.nextDouble() * 3;
        double breakfastKw = 1.0 + rnd.nextDouble();
        double dinnerKw = (0.6 + 0.4 * rnd.nextDouble()) * cfg.energy().cookingPowerKw();
        int dinnerLen = 6 + rnd.nextInt(4);
        windowStep = (int) Math.round((o.wakeTime() + 0.5 + rnd.nextDouble()) * 12);

        double weekendShift = workday ? 0 : 1.0;
        wake = clamp(o.wakeTime() + weekendShift + jWake + late * 0.5, 4, 12);
        sleep = clamp(o.sleepTime() + jSleep + late * 0.5, wake + 8, 23.9);
        if (workday && !remoteWork && !away) {
            leave = clamp(o.leaveTime() + jLeave, wake + 0.3, 14);
            ret = clamp(o.returnTime() + jRet + late, leave + 1, sleep - 0.5);
        } else {
            leave = Double.NaN;
            ret = Double.NaN;
        }
        if (!workday && !away && outingDraw < o.weekendOutingProbability()) {
            outingStart = outingStartDraw;
            outingEnd = outingStartDraw + outingLenDraw;
        } else {
            outingStart = Double.NaN;
            outingEnd = Double.NaN;
        }
        if (away) {
            return;
        }
        addLoad(wake + 0.3, 3, breakfastKw);
        if (isHome(13.0)) {
            addLoad(13.0, 4, 0.5 * cfg.energy().cookingPowerKw());
        }
        double dinner = Double.isNaN(ret) ? 18.5 : ret + 0.75;
        addLoad(Math.min(dinner, sleep - 1.5), dinnerLen, dinnerKw);
        if (cfg.waterHeater().enabled()) {
            drawKwh[stepOf(wake + 0.2)] += cfg.waterHeater().morningUseKwh();
            drawKwh[stepOf(sleep - 1.0)] += cfg.waterHeater().eveningUseKwh();
        }
    }

    private void addLoad(double hour, int steps, double kw) {
        int s0 = stepOf(hour);
        for (int k = 0; k < steps && s0 + k < cookingKw.length; k++) {
            cookingKw[s0 + k] += kw;
        }
    }

    private static int stepOf(double hour) {
        return Math.max(0, Math.min(Observation.STEPS_PER_DAY - 1, (int) Math.floor(hour * 12)));
    }

    boolean isHome(double hour) {
        if (away) {
            return false;
        }
        if (!Double.isNaN(leave) && hour >= leave && hour < ret) {
            return false;
        }
        return Double.isNaN(outingStart) || hour < outingStart || hour >= outingEnd;
    }

    boolean isAsleep(double hour) {
        return hour < wake || hour >= sleep;
    }

    private static double gauss(SplittableRandom rnd) {
        double u1 = Math.max(rnd.nextDouble(), 1e-12);
        double u2 = rnd.nextDouble();
        return Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2);
    }

    private static double clamp(double v, double lo, double hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
