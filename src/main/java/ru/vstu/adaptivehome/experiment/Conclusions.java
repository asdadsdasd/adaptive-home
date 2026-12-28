package ru.vstu.adaptivehome.experiment;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Формирование текстовых выводов по результатам сравнения стратегий. */
final class Conclusions {

    private Conclusions() {
    }

    static List<String> build(ExperimentResult res) {
        List<String> out = new ArrayList<>();
        StrategyResult p = res.strategy(Strategy.PROPOSED.name());
        StrategyResult base = res.strategy(Strategy.SCENARIO.name());
        if (p == null || base == null) {
            return out;
        }
        out.add(String.format(Locale.ROOT,
                "Предлагаемый метод изменил стоимость энергии на %s относительно сценарного управления "
                        + "(%s против %s руб. за %d сут.).",
                signedPercent(-p.savingPercent), num(p.cost), num(base.cost), res.evalDays));
        out.add(String.format(Locale.ROOT,
                "Ручных вмешательств в сутки: %s у метода против %s у сценариев; сводный дискомфорт %s против %s.",
                num(p.interventionsPerDay), num(base.interventionsPerDay), num(p.discomfortPerDay),
                num(base.discomfortPerDay)));
        out.add(p.violations == 0
                ? "Нарушений жёстких ограничений у метода нет: слой-щит гарантирует их выполнение на каждом шаге."
                : "Нарушений жёстких ограничений у метода: " + p.violations + ".");

        StrategyResult mpc = res.strategy(Strategy.MPC.name());
        if (mpc != null) {
            out.add(String.format(Locale.ROOT,
                    "Классическое MPC с паспортной моделью и уставками расписания: экономия %s, %s вмешательств "
                            + "в сутки, дискомфорт %s, %d нарушений ограничений.",
                    signedPercent(mpc.savingPercent), num(mpc.interventionsPerDay), num(mpc.discomfortPerDay),
                    mpc.violations));
        }
        StrategyResult th = res.strategy(Strategy.THERMOSTAT.name());
        if (th != null) {
            out.add(String.format(Locale.ROOT,
                    "Обучаемый термостат: экономия %s, %s вмешательств в сутки, дискомфорт %s.",
                    signedPercent(th.savingPercent), num(th.interventionsPerDay), num(th.discomfortPerDay)));
        }
        if (p.adaptationApplicable) {
            StringBuilder sb = new StringBuilder("Время адаптации после события «" + res.eventTitle + "»: ");
            List<String> parts = new ArrayList<>();
            for (StrategyResult r : res.strategies) {
                if (r.adaptationApplicable) {
                    parts.add(r.title + " — " + (r.adaptationDays == null ? "не адаптировалась"
                            : r.adaptationDays + " сут."));
                }
            }
            sb.append(String.join("; ", parts)).append('.');
            out.add(sb.toString());
        }
        for (StrategyResult r : res.strategies) {
            if (r.ablation) {
                out.add(String.format(Locale.ROOT, "%s: экономия %s, %s вмешательств в сутки, дискомфорт %s, нарушений %d.",
                        r.title, signedPercent(r.savingPercent), num(r.interventionsPerDay), num(r.discomfortPerDay),
                        r.violations));
            }
        }
        return out;
    }

    private static String num(double v) {
        return String.format(Locale.ROOT, "%.2f", v).replace('.', ',');
    }

    private static String signedPercent(double v) {
        return String.format(Locale.ROOT, "%+.1f %%", v).replace('.', ',');
    }
}
