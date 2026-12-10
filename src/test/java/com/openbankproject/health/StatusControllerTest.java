package com.openbankproject.health;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.openbankproject.health.HealthCheckSnapshot.Status.healthy;
import static com.openbankproject.health.HealthCheckSnapshot.Status.unhealthy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * /health is liveness and answers ok whatever the dependencies do; /status is readiness, as JSON for
 * monitors or as a page for people, and answers 503 only when a core dependency is down.
 */
class StatusControllerTest {

    private HealthCheckRegistry registry;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        registry = mock(HealthCheckRegistry.class);
        StatusController controller = new StatusController();
        ReflectionTestUtils.setField(controller, "registry", registry);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
    }

    private void services(HealthCheckSnapshot... snapshots) {
        Map<String, HealthCheckSnapshot> map = new LinkedHashMap<>();
        for (HealthCheckSnapshot snapshot : snapshots) {
            map.put(snapshot.getService(), snapshot);
        }
        when(registry.getSnapshots()).thenReturn(map);
    }

    private static HealthCheckSnapshot checked(String name, boolean soft, HealthCheckSnapshot.Status status, String error) {
        Map<String, String> details = new LinkedHashMap<>();
        details.put("url", "http://obp.test/\"root\"");
        return HealthCheckSnapshot.unknown(name, 60_000, soft).withResult(status, 7L, error, details);
    }

    @Test
    @DisplayName("/health is ok even when every dependency is down")
    void liveness() throws Exception {
        services(checked("OBP API", false, unhealthy, "down"));
        mockMvc.perform(get("/health"))
                .andExpect(status().isOk())
                .andExpect(content().json("{\"status\":\"ok\"}"));
    }

    @Test
    @DisplayName("JSON: every service with its effective status, the counts, and the build stamp")
    void statusAsJson() throws Exception {
        services(checked("OBP API", false, healthy, null), checked("Redis", true, unhealthy, "Connection \"refused\"\n"));

        mockMvc.perform(get("/status").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.app").value("obp-hola"))
                .andExpect(jsonPath("$.overallStatus").value("partial"))
                .andExpect(jsonPath("$.healthPercentage").value(50))
                .andExpect(jsonPath("$.summary.total").value(2))
                .andExpect(jsonPath("$.summary.unhealthy").value(1))
                .andExpect(jsonPath("$.git_commit").isString())
                .andExpect(jsonPath("$.git_dirty").isBoolean())
                .andExpect(jsonPath("$.uptimeSeconds").isNumber())
                .andExpect(jsonPath("$.services['OBP API'].status").value("healthy"))
                .andExpect(jsonPath("$.services['OBP API'].responseTimeMs").value(7))
                .andExpect(jsonPath("$.services['OBP API'].details.url").value("http://obp.test/\"root\""))
                .andExpect(jsonPath("$.services['OBP API'].error").doesNotExist())
                .andExpect(jsonPath("$.services.Redis.soft").value(true))
                .andExpect(jsonPath("$.services.Redis.consecutiveFailures").value(1))
                .andExpect(jsonPath("$.services.Redis.error").value("Connection \"refused\"\n"));
    }

    @Test
    @DisplayName("a core service down answers 503, as JSON and as the page")
    void coreDownIsUnavailable() throws Exception {
        services(checked("OBP API", false, unhealthy, "HTTP 500"));
        mockMvc.perform(get("/status").accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.overallStatus").value("unhealthy"));
        mockMvc.perform(get("/status"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_HTML));
    }

    @Test
    @DisplayName("the page shows each card, escapes what services report, and marks soft, never-checked and stale")
    void statusAsPage() throws Exception {
        HealthCheckSnapshot stale = new HealthCheckSnapshot("OBP-OIDC", healthy, null, null,
                Instant.now().minusSeconds(600), 0, 60_000, null, false);
        services(checked("OBP API", false, unhealthy, "<script>alert(1)</script>"),
                HealthCheckSnapshot.unknown("Redis", 60_000, true), stale);

        mockMvc.perform(get("/status").accept(MediaType.TEXT_HTML))
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().string(containsString("OBP Hola &mdash; System Status")))
                .andExpect(content().string(containsString("Error: &lt;script&gt;alert(1)&lt;/script&gt;")))
                .andExpect(content().string(not(containsString("<script>alert(1)"))))
                .andExpect(content().string(containsString("http://obp.test/&quot;root&quot;")))
                .andExpect(content().string(containsString("Consecutive Failures: 1")))
                .andExpect(content().string(containsString("soft dependency")))
                .andExpect(content().string(containsString("Last Checked: <b>never</b>")))
                .andExpect(content().string(containsString("stale &mdash; older than two intervals")))
                .andExpect(content().string(containsString("Response Time: <b>7ms</b>")))
                .andExpect(content().string(containsString("(checked every 60s)")));
    }

    @Test
    @DisplayName("all healthy is a 200 page with the healthy colour")
    void healthyPage() throws Exception {
        services(checked("OBP API", false, healthy, null));
        mockMvc.perform(get("/status"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString(">healthy</div>")))
                .andExpect(content().string(containsString("&#10003;")));
    }
}
