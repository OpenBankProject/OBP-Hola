package com.openbankproject.health;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.openbankproject.health.HealthCheckSnapshot.Status.healthy;
import static com.openbankproject.health.HealthCheckSnapshot.Status.unhealthy;
import static com.openbankproject.health.HealthCheckSnapshot.Status.unknown;
import static org.assertj.core.api.Assertions.assertThat;

/** One snapshot per service, and the overall verdict /status answers with: never optimistic. */
class HealthSummaryTest {

    private static final long INTERVAL = 60_000;

    private static HealthCheckSnapshot core(String name) {
        return HealthCheckSnapshot.unknown(name, INTERVAL, false);
    }

    private static HealthCheckSnapshot soft(String name) {
        return HealthCheckSnapshot.unknown(name, INTERVAL, true);
    }

    private static Map<String, HealthCheckSnapshot> services(HealthCheckSnapshot... snapshots) {
        Map<String, HealthCheckSnapshot> services = new LinkedHashMap<>();
        for (HealthCheckSnapshot snapshot : snapshots) {
            services.put(snapshot.getService(), snapshot);
        }
        return services;
    }

    @Test
    @DisplayName("a service never checked is unknown; failures count up, a success resets them and clears the error")
    void snapshotLifecycle() {
        HealthCheckSnapshot never = core("OBP API");
        assertThat(never.getStatus()).isEqualTo(unknown);
        assertThat(never.getLastChecked()).isEqualTo(Instant.EPOCH);
        assertThat(never.isStale(Instant.now())).as("unknown is never stale").isFalse();
        assertThat(never.getDetails()).isEmpty();

        HealthCheckSnapshot failed = never.withResult(unhealthy, 12L, "HTTP 500", Collections.singletonMap("k", "v"));
        HealthCheckSnapshot failedAgain = failed.withResult(unhealthy, 13L, "HTTP 502", null);
        assertThat(failedAgain.getConsecutiveFailures()).isEqualTo(2);
        assertThat(failedAgain.getError()).isEqualTo("HTTP 502");
        assertThat(failedAgain.getDetails()).isEmpty();
        assertThat(failedAgain.getResponseTimeMs()).isEqualTo(13L);

        HealthCheckSnapshot stillUnknown = failedAgain.withResult(unknown, null, "no answer", null);
        assertThat(stillUnknown.getConsecutiveFailures()).as("unknown leaves the count").isEqualTo(2);
        assertThat(stillUnknown.getError()).isEqualTo("no answer");

        HealthCheckSnapshot recovered = stillUnknown.withResult(healthy, 5L, "ignored", null);
        assertThat(recovered.getConsecutiveFailures()).isZero();
        assertThat(recovered.getError()).isNull();
        assertThat(recovered.getService()).isEqualTo("OBP API");
        assertThat(recovered.getIntervalMs()).isEqualTo(INTERVAL);
        assertThat(recovered.isSoft()).isFalse();
    }

    @Test
    @DisplayName("a result older than two intervals is stale and counts as unknown")
    void staleness() {
        HealthCheckSnapshot checked = core("OBP API").withResult(healthy, 5L, null, null);
        Instant now = checked.getLastChecked();
        assertThat(checked.effectiveStatus(now.plusMillis(2 * INTERVAL))).isEqualTo(healthy);
        assertThat(checked.isStale(now.plusMillis(2 * INTERVAL + 1))).isTrue();
        assertThat(checked.effectiveStatus(now.plusMillis(2 * INTERVAL + 1))).isEqualTo(unknown);

        HealthSummary summary = HealthSummary.of(services(checked), now.plusMillis(3 * INTERVAL));
        assertThat(summary.getStale()).isEqualTo(1);
        assertThat(summary.getUnknown()).isEqualTo(1);
        assertThat(summary.getOverallStatus()).isEqualTo(HealthSummary.Overall.unknown);
    }

    @Test
    @DisplayName("nothing monitored, or anything not yet known, is unknown; only all fresh and healthy is healthy")
    void overall() {
        Instant now = Instant.now();
        HealthSummary nothing = HealthSummary.of(Collections.emptyMap(), now);
        assertThat(nothing.getOverallStatus()).isEqualTo(HealthSummary.Overall.unknown);
        assertThat(nothing.getHealthPercentage()).isZero();
        assertThat(nothing.isServing()).isTrue();

        HealthCheckSnapshot api = core("OBP API").withResult(healthy, 1L, null, null);
        HealthCheckSnapshot oidc = core("OBP-OIDC").withResult(healthy, 1L, null, null);
        HealthCheckSnapshot redis = soft("Redis").withResult(healthy, 1L, null, null);
        now = Instant.now();

        HealthSummary allHealthy = HealthSummary.of(services(api, oidc, redis), now);
        assertThat(allHealthy.getOverallStatus()).isEqualTo(HealthSummary.Overall.healthy);
        assertThat(allHealthy.getHealthPercentage()).isEqualTo(100);
        assertThat(allHealthy.getTotal()).isEqualTo(3);
        assertThat(allHealthy.getHealthy()).isEqualTo(3);
        assertThat(allHealthy.getTimestamp()).isEqualTo(now);
        assertThat(allHealthy.getServices()).containsOnlyKeys("OBP API", "OBP-OIDC", "Redis");

        HealthSummary oneUnknown = HealthSummary.of(services(api, core("OBP-OIDC"), redis), now);
        assertThat(oneUnknown.getOverallStatus()).isEqualTo(HealthSummary.Overall.unknown);
        assertThat(oneUnknown.getHealthPercentage()).isEqualTo(67);
    }

    @Test
    @DisplayName("a failing core service makes the app unready; a failing soft one only degrades it")
    void coreAndSoftFailures() {
        HealthCheckSnapshot api = core("OBP API").withResult(healthy, 1L, null, null);
        HealthCheckSnapshot oidcDown = core("OBP-OIDC").withResult(unhealthy, 1L, "refused", null);
        HealthCheckSnapshot redisDown = soft("Redis").withResult(unhealthy, 1L, "refused", null);
        Instant now = Instant.now();

        HealthSummary softDown = HealthSummary.of(services(api, core("OBP-OIDC").withResult(healthy, 1L, null, null), redisDown), now);
        assertThat(softDown.getOverallStatus()).isEqualTo(HealthSummary.Overall.partial);
        assertThat(softDown.isServing()).isTrue();
        assertThat(softDown.getUnhealthy()).isEqualTo(1);

        HealthSummary coreDown = HealthSummary.of(services(api, oidcDown, redisDown), now);
        assertThat(coreDown.getOverallStatus()).isEqualTo(HealthSummary.Overall.unhealthy);
        assertThat(coreDown.isServing()).isFalse();
        assertThat(coreDown.getUnhealthy()).isEqualTo(2);
        assertThat(coreDown.getHealthPercentage()).isEqualTo(33);
    }
}
