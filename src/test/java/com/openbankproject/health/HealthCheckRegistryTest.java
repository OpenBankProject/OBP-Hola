package com.openbankproject.health;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import com.openbankproject.testsupport.FakeUpstream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.net.ServerSocket;
import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import static com.openbankproject.health.HealthCheckSnapshot.Status.healthy;
import static com.openbankproject.health.HealthCheckSnapshot.Status.unhealthy;
import static com.openbankproject.health.HealthCheckSnapshot.Status.unknown;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The background checks behind /status, run against local servers: OBP-API's root, each identity
 * provider's discovery document (and whether Hola actually loaded it), and Redis.
 */
class HealthCheckRegistryTest {

    private FakeUpstream upstream;
    private RedisConnection redis;
    private RestTemplate unusedRestTemplate;

    @BeforeEach
    void setUp() {
        upstream = FakeUpstream.start();
        redis = mock(RedisConnection.class);
        unusedRestTemplate = mock(RestTemplate.class);
    }

    @AfterEach
    void tearDown() {
        upstream.close();
    }

    @SuppressWarnings("unchecked")
    private HealthCheckRegistry registry(String obpBaseUrl, IdentityProviders providers) {
        RedisTemplate<String, Object> redisTemplate = mock(RedisTemplate.class);
        RedisConnectionFactory factory = mock(RedisConnectionFactory.class);
        when(redisTemplate.getRequiredConnectionFactory()).thenReturn(factory);
        when(factory.getConnection()).thenReturn(redis);
        HealthCheckRegistry registry = new HealthCheckRegistry();
        ReflectionTestUtils.setField(registry, "obpBaseUrl", obpBaseUrl);
        ReflectionTestUtils.setField(registry, "redisTemplate", redisTemplate);
        ReflectionTestUtils.setField(registry, "identityProviders", providers);
        return registry;
    }

    /** A provider whose discovery document is served by the fake, loaded (or not) into Hola. */
    private IdentityProviderConfig provider(String id, String name, boolean loaded) {
        IdentityProviderConfig provider = new IdentityProviderConfig(id, name, upstream.base() + "/" + id, "hola", "secret",
                null, null, "http://hola.test/main.html", unusedRestTemplate);
        if (loaded) {
            WellKnown wellKnown = new WellKnown();
            wellKnown.issuer = upstream.base() + "/" + id;
            wellKnown.tokenEndpoint = wellKnown.issuer + "/token";
            wellKnown.authorizationEndpoint = wellKnown.issuer + "/auth";
            ReflectionTestUtils.setField(provider, "openIDConfiguration", wellKnown);
        } else {
            ReflectionTestUtils.setField(provider, "lastFailedFetch", System.currentTimeMillis());
        }
        return provider;
    }

    @Test
    @DisplayName("before the first sweep every service is unknown, Redis registered soft")
    void startsUnknown() {
        Map<String, HealthCheckSnapshot> snapshots = new HealthCheckRegistry().getSnapshots();
        assertThat(snapshots).containsOnlyKeys("OBP API", "OBP-OIDC", "Redis");
        assertThat(snapshots.values()).allMatch(s -> s.getStatus() == unknown);
        assertThat(snapshots.get("Redis").isSoft()).isTrue();
        assertThat(snapshots.get("OBP API").isSoft()).isFalse();
        assertThat(new HealthCheckRegistry().now()).isNotNull();
    }

    @Test
    @DisplayName("everything answering, and the provider's configuration loaded, is healthy with its details")
    void allHealthy() {
        upstream.on("GET", "/obp/v5.1.0/root", 200, "{}");
        upstream.on("GET", "/oidc/.well-known/openid-configuration", 200, "{}");
        when(redis.ping()).thenReturn("PONG");
        HealthCheckRegistry registry = registry(upstream.base(),
                new IdentityProviders(Collections.singletonList(provider("oidc", "OBP-OIDC", true))));

        registry.runChecks();

        Map<String, HealthCheckSnapshot> snapshots = registry.getSnapshots();
        assertThat(snapshots.values()).allMatch(s -> s.getStatus() == healthy);
        assertThat(snapshots.get("OBP API").getDetails()).containsEntry("OBP_BASE_URL", upstream.base());
        assertThat(snapshots.get("OBP-OIDC").getDetails())
                .containsEntry("wellKnownUrl", upstream.base() + "/oidc/.well-known/openid-configuration")
                .containsEntry("issuer", upstream.base() + "/oidc")
                .containsEntry("authorization_endpoint", upstream.base() + "/oidc/auth");
        assertThat(snapshots.get("Redis").getDetails()).containsEntry("ping", "PONG");
        assertThat(upstream.calls()).hasSize(2);
    }

    @Test
    @DisplayName("an error status, a refused connection, a configuration never loaded and Redis down are unhealthy with the reason")
    void failures() throws Exception {
        upstream.on("GET", "/obp/v5.1.0/root", 500, "{}");
        upstream.on("GET", "/oidc/.well-known/openid-configuration", 200, "{}");
        when(redis.ping()).thenThrow(new RedisConnectionFailureException("Connection refused"));
        HealthCheckRegistry registry = registry(upstream.base(),
                new IdentityProviders(Collections.singletonList(provider("oidc", "OBP-OIDC", false))));

        registry.runChecks();
        registry.runChecks();

        Map<String, HealthCheckSnapshot> snapshots = registry.getSnapshots();
        assertThat(snapshots.get("OBP API").getStatus()).isEqualTo(unhealthy);
        assertThat(snapshots.get("OBP API").getError()).isEqualTo("HTTP 500 from " + upstream.base() + "/obp/v5.1.0/root");
        assertThat(snapshots.get("OBP API").getConsecutiveFailures()).isEqualTo(2);
        assertThat(snapshots.get("OBP-OIDC").getStatus()).isEqualTo(unhealthy);
        assertThat(snapshots.get("OBP-OIDC").getError()).isEqualTo("reachable, but no OIDC configuration could be loaded");
        assertThat(snapshots.get("OBP-OIDC").getDetails()).doesNotContainKey("issuer");
        assertThat(snapshots.get("Redis").getStatus()).isEqualTo(unhealthy);
        assertThat(snapshots.get("Redis").getError()).isEqualTo("RedisConnectionFailureException: Connection refused");

        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        HealthCheckRegistry unreachable = registry("http://127.0.0.1:" + closedPort, null);
        unreachable.runChecks();
        assertThat(unreachable.getSnapshots().get("OBP API").getError()).startsWith("ConnectException");
        assertThat(unreachable.getSnapshots().get("OBP-OIDC").getStatus())
                .as("without identity providers there is nothing to check").isEqualTo(unknown);
    }

    @Test
    @DisplayName("an identity provider whose discovery document does not answer is unhealthy, whatever was loaded")
    void providerNotAnswering() {
        upstream.on("GET", "/obp/v5.1.0/root", 200, "{}");
        HealthCheckRegistry registry = registry(upstream.base(),
                new IdentityProviders(Collections.singletonList(provider("oidc", "OBP-OIDC", true))));
        registry.runChecks();
        assertThat(registry.getSnapshots().get("OBP-OIDC").getStatus()).isEqualTo(unhealthy);
        assertThat(registry.getSnapshots().get("OBP-OIDC").getError()).startsWith("HTTP 404");
    }

    @Test
    @DisplayName("with a choice of providers each is reported under its own name, and the single entry goes")
    void severalProviders() {
        upstream.on("GET", "/obp/v5.1.0/root", 200, "{}");
        upstream.on("GET", "/oidc/.well-known/openid-configuration", 200, "{}");
        upstream.on("GET", "/kc/.well-known/openid-configuration", 503, "{}");
        when(redis.ping()).thenReturn(null);
        HealthCheckRegistry registry = registry(upstream.base(), new IdentityProviders(Arrays.asList(
                provider("oidc", "OBP-OIDC", true), provider("kc", "Keycloak", true))));

        registry.runChecks();

        Map<String, HealthCheckSnapshot> snapshots = registry.getSnapshots();
        assertThat(snapshots).containsOnlyKeys("OBP API", "Redis", "Identity provider OBP-OIDC", "Identity provider Keycloak");
        assertThat(snapshots.get("Identity provider OBP-OIDC").getStatus()).isEqualTo(healthy);
        assertThat(snapshots.get("Identity provider Keycloak").getStatus()).isEqualTo(unhealthy);
        assertThat(snapshots.get("Identity provider Keycloak").isSoft()).isFalse();
        assertThat(snapshots.get("Redis").getDetails()).containsEntry("ping", "");
        verify(unusedRestTemplate, never()).getForObject(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.<Class<Object>>any());
    }
}
