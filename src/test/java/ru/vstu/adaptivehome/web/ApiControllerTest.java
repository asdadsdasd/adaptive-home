package ru.vstu.adaptivehome.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = {"adaptive-home.runs-dir=target/test-data/runs",
        "adaptive-home.presets-dir=target/test-data/presets"})
@AutoConfigureMockMvc
class ApiControllerTest {

    @Autowired
    MockMvc mvc;

    @Autowired
    ObjectMapper mapper;

    @Test
    void listsPresetsAndStrategies() throws Exception {
        mvc.perform(get("/api/presets")).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value("winter-base"));
        mvc.perform(get("/api/strategies")).andExpect(status().isOk())
                .andExpect(jsonPath("$[3].id").value("PROPOSED"));
    }

    @Test
    void rejectsUnknownPresetAndStrategy() throws Exception {
        mvc.perform(post("/api/runs").contentType(MediaType.APPLICATION_JSON).content("{\"presetId\":\"nope\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error").exists());
        mvc.perform(post("/api/runs").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"presetId\":\"winter-base\",\"strategies\":[\"XYZ\"]}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void runsExperimentAndReturnsTrace() throws Exception {
        String id = startAndWait("{\"presetId\":\"winter-base\",\"days\":2,\"strategies\":[\"PROPOSED\"]}");
        mvc.perform(get("/api/runs/" + id)).andExpect(status().isOk())
                .andExpect(jsonPath("$.strategies.length()").value(2));
        mvc.perform(get("/api/runs/" + id + "/trace?zone=0&from=0&days=1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.hours.length()").value(288))
                .andExpect(jsonPath("$.occupied.length()").value(288))
                .andExpect(jsonPath("$.strategies[1].temp.length()").value(288));
    }

    @Test
    void runsSeriesWithStatistics() throws Exception {
        String id = startAndWait("{\"presetId\":\"winter-base\",\"days\":2,\"repeats\":3,"
                + "\"strategies\":[\"PROPOSED\"]}");
        JsonNode s = mapper.readTree(mvc.perform(get("/api/series/" + id)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString());
        assertEquals(3, s.get("seeds").size());
        assertEquals(4, s.get("comparisons").size());
        assertTrue(s.get("strategies").get(0).get("summary").has("COST"));
    }

    private String startAndWait(String body) throws Exception {
        JsonNode started = mapper.readTree(mvc.perform(post("/api/runs").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        String id = started.get("id").asText();
        for (int i = 0; i < 300; i++) {
            JsonNode p = mapper.readTree(mvc.perform(get("/api/progress/" + id)).andReturn().getResponse()
                    .getContentAsString());
            String st = p.get("status").asText();
            if ("DONE".equals(st)) {
                return id;
            }
            if ("FAILED".equals(st) || "CANCELLED".equals(st)) {
                fail("Эксперимент завершился со статусом " + st + ": " + p.get("message").asText());
            }
            Thread.sleep(100);
        }
        fail("Эксперимент не завершился вовремя");
        return id;
    }
}
