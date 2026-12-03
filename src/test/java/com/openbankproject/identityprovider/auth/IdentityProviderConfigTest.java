package com.openbankproject.identityprovider.auth;

import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * How Hola authenticates to its identity provider: with a client secret (OBP-OIDC's default) or with
 * private_key_jwt (e.g. Keycloak with "Signed JWT" and a JWKS URL). Exactly one may be configured.
 */
class IdentityProviderConfigTest {

    private static final String ISSUER = "http://idp.test/realms/obp";
    private static final String TOKEN_ENDPOINT = ISSUER + "/protocol/openid-connect/token";

    @Test
    @DisplayName("a client secret is sent as client_secret, and no JWKS is published")
    void clientSecret() throws Exception {
        IdentityProviderConfig config = configured("the-secret", "");

        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        config.addClientAuthentication(body);
        assertEquals("the-secret", body.getFirst("client_secret"));
        assertNull(body.getFirst("client_assertion"));

        Map<String, String> query = new LinkedHashMap<>();
        query.put("client_id", "hola");
        config.addRequestObject(query);
        assertFalse(query.containsKey("request"), "no request object without a signing key");

        assertEquals(Collections.emptyList(), config.publicJwkSet().get("keys"));
    }

    @Test
    @DisplayName("private_key_jwt signs a client assertion and a request object, and publishes only the public key")
    void privateKeyJwt() throws Exception {
        ECKey key = new ECKeyGenerator(Curve.P_256).generate(); // no kid on purpose
        IdentityProviderConfig config = configured("", key.toJSONString());

        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        config.addClientAuthentication(body);
        assertNull(body.getFirst("client_secret"));
        assertEquals("urn:ietf:params:oauth:client-assertion-type:jwt-bearer", body.getFirst("client_assertion_type"));

        JWKSet published = JWKSet.parse(config.publicJwkSet());
        assertEquals(1, published.getKeys().size());
        JWK publicKey = published.getKeys().get(0);
        assertFalse(publicKey.isPrivate(), "the private part must never be published");
        assertNotNull(publicKey.getKeyID(), "a kid is derived when the configured key has none");

        SignedJWT assertion = SignedJWT.parse(body.getFirst("client_assertion"));
        assertEquals(publicKey.getKeyID(), assertion.getHeader().getKeyID());
        assertTrue(assertion.verify(new ECDSAVerifier(publicKey.toECKey())));
        JWTClaimsSet claims = assertion.getJWTClaimsSet();
        assertEquals("hola", claims.getIssuer());
        assertEquals("hola", claims.getSubject());
        assertEquals(Collections.singletonList(TOKEN_ENDPOINT), claims.getAudience());
        assertNotNull(claims.getExpirationTime());

        Map<String, String> query = new LinkedHashMap<>();
        query.put("client_id", "hola");
        query.put("response_type", "code+id_token");
        query.put("scope", "openid+ReadAccountsBasic");
        query.put("redirect_uri", "http%3A%2F%2Fhola.test%2Fmain.html");
        query.put("consent_id", "consent-under-test");
        query.put("code_challenge", "challenge-under-test");
        config.addRequestObject(query);

        SignedJWT requestObject = SignedJWT.parse(query.get("request"));
        assertTrue(requestObject.verify(new ECDSAVerifier(publicKey.toECKey())));
        JWTClaimsSet requested = requestObject.getJWTClaimsSet();
        assertEquals("code id_token", requested.getStringClaim("response_type"));
        assertEquals("openid ReadAccountsBasic", requested.getStringClaim("scope"));
        assertEquals("http://hola.test/main.html", requested.getStringClaim("redirect_uri"));
        assertEquals("consent-under-test", requested.getStringClaim("consent_id"));
        assertEquals("challenge-under-test", requested.getStringClaim("code_challenge"));
        assertEquals(Collections.singletonList(ISSUER), requested.getAudience());
        assertTrue(requested.getExpirationTime().getTime() > System.currentTimeMillis());
    }

    @Test
    @DisplayName("configuring both or neither credential is refused at startup")
    void exactlyOneCredential() throws Exception {
        String key = new ECKeyGenerator(Curve.P_256).generate().toJSONString();
        assertThrows(IllegalStateException.class, () -> configured("the-secret", key));
        assertThrows(IllegalStateException.class, () -> configured("", ""));
    }

    @Test
    @DisplayName("a signing algorithm that does not fit the key is refused at startup")
    void algorithmMustFitTheKey() throws Exception {
        String rsaKey = new com.nimbusds.jose.jwk.gen.RSAKeyGenerator(2048).generate().toJSONString();
        assertThrows(IllegalStateException.class, () -> configured("", rsaKey)); // default ES256
    }

    @Test
    @DisplayName("visitors arriving together while the provider is down make one discovery attempt, not one each")
    void concurrentCallersShareOneFailedDiscovery() throws Exception {
        java.util.concurrent.atomic.AtomicInteger attempts = new java.util.concurrent.atomic.AtomicInteger();
        RestTemplate unreachable = org.mockito.Mockito.mock(RestTemplate.class);
        org.mockito.Mockito.when(unreachable.getForObject(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(WellKnown.class))).thenAnswer(invocation -> {
            attempts.incrementAndGet();
            Thread.sleep(200); // a provider that takes its time to fail
            throw new org.springframework.web.client.ResourceAccessException("connect timed out");
        });
        IdentityProviderConfig config = new IdentityProviderConfig();
        ReflectionTestUtils.setField(config, "restTemplate", unreachable);
        ReflectionTestUtils.setField(config, "wellKnownUrl", ISSUER + "/.well-known/openid-configuration");

        int visitors = 6;
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(visitors);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<Boolean>> answers = new java.util.ArrayList<>();
        for (int i = 0; i < visitors; i++) {
            answers.add(pool.submit(() -> {
                start.await();
                return config.isAvailable();
            }));
        }
        start.countDown();
        for (java.util.concurrent.Future<Boolean> answer : answers) {
            assertFalse(answer.get(10, java.util.concurrent.TimeUnit.SECONDS));
        }
        pool.shutdown();

        assertEquals(1, attempts.get(), "the others must take the failure, not try again");
    }

    private static IdentityProviderConfig configured(String clientSecret, String jwkPrivateKey) throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer idp = MockRestServiceServer.bindTo(restTemplate).build();
        idp.expect(requestTo(ISSUER + "/.well-known/openid-configuration"))
                .andRespond(withSuccess("{\"issuer\":\"" + ISSUER + "\",\"token_endpoint\":\"" + TOKEN_ENDPOINT + "\"}",
                        MediaType.APPLICATION_JSON));

        IdentityProviderConfig config = new IdentityProviderConfig();
        ReflectionTestUtils.setField(config, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(config, "wellKnownUrl", ISSUER + "/.well-known/openid-configuration");
        ReflectionTestUtils.setField(config, "clientId", "hola");
        ReflectionTestUtils.setField(config, "clientSecret", clientSecret);
        ReflectionTestUtils.setField(config, "jwkPrivateKey", jwkPrivateKey);
        ReflectionTestUtils.setField(config, "jwsAlg", "ES256");
        ReflectionTestUtils.invokeMethod(config, "initiate");
        return config;
    }
}
