package ru.vstu.adaptivehome.experiment;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import ru.vstu.adaptivehome.config.HomeConfig;
import ru.vstu.adaptivehome.config.SimulationConfig;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ExperimentSeriesTest {

    private static HomeConfig preset(int days, long seed) throws Exception {
        try (InputStream in = ExperimentSeriesTest.class.getResourceAsStream("/presets/01-winter-base.json")) {
            HomeConfig cfg = new ObjectMapper().readValue(in, HomeConfig.class);
            return cfg.withSimulation(new SimulationConfig(days, seed));
        }
    }

    @Test
    void sameSeedGivesSameResult() throws Exception {
        ExperimentRunner runner = new ExperimentRunner(2);
        ExperimentResult a = runner.run(preset(2, 7), new RunProgress("a", "test"));
        ExperimentResult b = runner.run(preset(2, 7), new RunProgress("b", "test"));
        for (StrategyResult s : a.strategies) {
            StrategyResult t = b.strategy(s.id);
            assertEquals(s.cost, t.cost, 0, s.id);
            assertEquals(s.interventionsTotal, t.interventionsTotal, s.id);
        }
    }

    @Test
    void seriesSummarisesAndComparesRuns() throws Exception {
        List<ExperimentResult> runs = new ArrayList<>();
        SeriesResult s = ExperimentSeries.run(new ExperimentRunner(2), preset(2, 100), 3, "series-test", runs::add);

        assertEquals(List.of(100L, 101L, 102L), s.seeds);
        assertEquals(3, runs.size());
        SeriesResult.StrategySeries proposed = s.strategy(Strategy.PROPOSED.name());
        assertNotNull(proposed);
        assertEquals(3, proposed.values.get(SeriesResult.Metric.COST).length);
        // повторения с разными зёрнами дают разные условия
        double[] cost = s.strategy(Strategy.SCENARIO.name()).values.get(SeriesResult.Metric.COST);
        assertNotEquals(cost[0], cost[1]);

        int others = s.strategies.size() - 1;
        assertEquals(others * SeriesResult.Metric.compared().size(), s.comparisons.size());
        for (SeriesResult.Comparison c : s.comparisons) {
            assertTrue(c.pWilcoxon() >= 0 && c.pWilcoxon() <= 1);
            assertTrue(c.pStudent() >= 0 && c.pStudent() <= 1);
            assertTrue(c.wins() >= 0 && c.wins() <= 3);
        }
        // значения серии совпадают с результатами отдельных повторений
        for (int k = 0; k < 3; k++) {
            assertEquals(runs.get(k).strategy(Strategy.PROPOSED.name()).cost,
                    proposed.values.get(SeriesResult.Metric.COST)[k], 0);
        }
    }
}
