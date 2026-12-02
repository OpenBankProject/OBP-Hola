package com.openbankproject.identityprovider.auth;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.OctetSequenceKey;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jose.jwk.gen.OctetSequenceKeyGenerator;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;
import java.util.Collections;
import java.util.Date;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Every check an id_token has to pass before Hola believes it, and the client key settings refused at
 * startup. The provider's JWKS is served through the provider's own RestTemplate.
 */
class IdTokenVerificationTest {

    private static final String ISSUER = "http://idp.test";
    private static final String JWKS = ISSUER + "/jwks";
    private static final String CLIENT_ID = "hola";
    private static final String NONCE = "nonce-1";

    private static RSAKey rsaKey;
    private static RSAKey rotatedKey;
    private static ECKey ecKey;

    private RestTemplate restTemplate;
    private MockRestServiceServer server;
    private IdentityProviderConfig provider;

    @BeforeAll
    static void keys() throws Exception {
        rsaKey = new RSAKeyGenerator(2048).keyID("rsa-1").generate();
        rotatedKey = new RSAKeyGenerator(2048).keyID("rsa-2").generate();
        ecKey = new ECKeyGenerator(Curve.P_256).keyID("ec-1").generate();
    }

    @BeforeEach
    void setUp() {
        restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        provider = new IdentityProviderConfig("p", "Provider", ISSUER, CLIENT_ID, "secret", null, null,
                "http://hola.test/main.html", restTemplate);
        WellKnown wellKnown = new WellKnown();
        wellKnown.issuer = ISSUER;
        wellKnown.jwksUri = JWKS;
        ReflectionTestUtils.setField(provider, "openIDConfiguration", wellKnown);
    }

    private void serveJwks(com.nimbusds.jose.jwk.JWK... keys) {
        server.expect(once(), requestTo(JWKS)).andRespond(withSuccess(
                new JWKSet(Arrays.asList(keys)).toPublicJWKSet().toString(), MediaType.APPLICATION_JSON));
    }

    private static JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().issuer(ISSUER).subject("psu").audience(CLIENT_ID)
                .expirationTime(new Date(System.currentTimeMillis() + 300_000)).claim("nonce", NONCE);
    }

    private static String rsa(RSAKey key, String keyId, JWTClaimsSet claims) throws Exception {
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(keyId).build(), claims);
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    @Test
    @DisplayName("a token signed with the provider's RSA or EC key, issued to Hola in aud, with this nonce, is accepted")
    void accepted() throws Exception {
        serveJwks(rsaKey, ecKey);
        assertThat(provider.verifyIdToken(rsa(rsaKey, "rsa-1", claims().build()), NONCE).getSubject()).isEqualTo("psu");

        SignedJWT ec = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID("ec-1").build(), claims().build());
        ec.sign(new ECDSASigner(ecKey));
        assertThat(provider.verifyIdToken(ec.serialize(), NONCE).getSubject()).isEqualTo("psu");
        assertThat(provider.verifyIdToken(ec.serialize(), null).getSubject()).as("no nonce to compare").isEqualTo("psu");
        server.verify();
    }

    @Test
    @DisplayName("a key the cached JWKS lacks is looked up again once, so a rotated provider key still works")
    void rotatedKey() throws Exception {
        serveJwks(rsaKey);
        provider.verifyIdToken(rsa(rsaKey, "rsa-1", claims().build()), NONCE);
        server.verify();

        server.reset();
        serveJwks(rsaKey, rotatedKey);
        assertThat(provider.verifyIdToken(rsa(rotatedKey, "rsa-2", claims().build()), NONCE)).isNotNull();
        server.verify();

        server.reset();
        serveJwks(rsaKey, rotatedKey);
        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rotatedKey, "unknown", claims().build()), NONCE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("no key in the provider's JWKS matches the id_token");
    }

    @Test
    @DisplayName("without a kid the single key of the set is used; with several keys none is guessed")
    void tokenWithoutKeyId() throws Exception {
        serveJwks(rsaKey);
        assertThat(provider.verifyIdToken(rsa(rsaKey, null, claims().build()), NONCE)).isNotNull();

        ReflectionTestUtils.setField(provider, "idTokenKeys", new JWKSet(Arrays.asList(rsaKey.toPublicJWK(), rotatedKey.toPublicJWK())));
        server.reset();
        serveJwks(rsaKey, rotatedKey);
        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rsaKey, null, claims().build()), NONCE))
                .hasMessage("no key in the provider's JWKS matches the id_token");
    }

    @Test
    @DisplayName("not a signed JWT, a forged signature, an unsupported key type: each refused with the reason")
    void signatureFailures() throws Exception {
        assertThatThrownBy(() -> provider.verifyIdToken("not.a.jwt", NONCE)).hasMessage("the id_token is not a signed JWT");
        assertThatThrownBy(() -> provider.verifyIdToken(new PlainJWT(claims().build()).serialize(), NONCE))
                .hasMessage("the id_token is not a signed JWT");

        serveJwks(rsaKey);
        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rotatedKey, "rsa-1", claims().build()), NONCE))
                .hasMessage("the id_token signature is invalid");

        OctetSequenceKey secret = new OctetSequenceKeyGenerator(256).keyID("hmac").generate();
        ReflectionTestUtils.setField(provider, "idTokenKeys", new JWKSet(secret));
        SignedJWT hmac = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.HS256).keyID("hmac").build(), claims().build());
        hmac.sign(new MACSigner(secret));
        assertThatThrownBy(() -> provider.verifyIdToken(hmac.serialize(), NONCE))
                .hasMessage("unsupported id_token key type oct");

        ReflectionTestUtils.setField(provider, "idTokenKeys", new JWKSet(ecKey.toPublicJWK()));
        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rsaKey, "ec-1", claims().build()), NONCE))
                .hasMessageStartingWith("the id_token signature cannot be checked");
    }

    @Test
    @DisplayName("another issuer, another client, an expired or undated token, another nonce: each refused")
    void claimFailures() throws Exception {
        ReflectionTestUtils.setField(provider, "idTokenKeys", new JWKSet(rsaKey.toPublicJWK()));

        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rsaKey, "rsa-1", claims().issuer("http://evil.test").build()), NONCE))
                .hasMessage("the id_token was issued by http://evil.test");
        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rsaKey, "rsa-1", claims().audience("other").build()), NONCE))
                .hasMessage("the id_token was not issued to this client");
        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rsaKey, "rsa-1", claims().audience((String) null).build()), NONCE))
                .hasMessage("the id_token was not issued to this client");
        assertThat(provider.verifyIdToken(rsa(rsaKey, "rsa-1", claims().audience("other").claim("azp", CLIENT_ID).build()), NONCE))
                .as("azp names the client").isNotNull();
        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rsaKey, "rsa-1",
                claims().expirationTime(new Date(System.currentTimeMillis() - 120_000)).build()), NONCE))
                .hasMessage("the id_token has expired");
        assertThat(provider.verifyIdToken(rsa(rsaKey, "rsa-1",
                claims().expirationTime(new Date(System.currentTimeMillis() - 30_000)).build()), NONCE))
                .as("a minute of clock skew is allowed").isNotNull();
        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rsaKey, "rsa-1", claims().expirationTime(null).build()), NONCE))
                .hasMessage("the id_token has expired");
        assertThatThrownBy(() -> provider.verifyIdToken(rsa(rsaKey, "rsa-1", claims().build()), "another-nonce"))
                .hasMessage("the id_token nonce does not match this session");
    }

    @Test
    @DisplayName("a provider without jwks_uri, or with an unreadable JWKS, cannot have its id_token checked")
    void noUsableJwks() throws Exception {
        String token = rsa(rsaKey, "rsa-1", claims().build());
        ReflectionTestUtils.setField(provider.wellKnown(), "jwksUri", null);
        assertThatThrownBy(() -> provider.verifyIdToken(token, NONCE))
                .hasMessage("the provider publishes no jwks_uri to check the id_token against");

        ReflectionTestUtils.setField(provider.wellKnown(), "jwksUri", JWKS);
        server.expect(requestTo(JWKS)).andRespond(withSuccess("not json", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> provider.verifyIdToken(token, NONCE)).hasMessage("the provider's JWKS cannot be read");
    }

    // ---------------------------------------------------------------------- client key settings

    private static IdentityProviderConfig withKey(String clientId, String jwk, String alg) {
        return new IdentityProviderConfig("kc", "Keycloak", ISSUER, clientId, null, jwk, alg, "http://hola.test/main.html",
                new RestTemplate());
    }

    @Test
    @DisplayName("a provider without a client id, with a public key, or a key the algorithm does not fit is refused")
    void refusedKeySettings() throws Exception {
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(withKey(" ", ecKey.toJSONString(), "ES256"), "validate"))
                .hasMessageContaining("has no client_id");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(withKey(CLIENT_ID, ecKey.toPublicJWK().toJSONString(), "ES256"), "validate"))
                .hasMessageContaining("must be a private JWK");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(withKey(CLIENT_ID, ecKey.toJSONString(), "ES384"), "validate"))
                .hasMessageContaining("cannot be used with this key");
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(withKey(CLIENT_ID, rsaKey.toJSONString(), "ES256"), "validate"))
                .hasMessageContaining("does not fit the RSA key");
        OctetSequenceKey secret = new OctetSequenceKeyGenerator(256).generate();
        assertThatThrownBy(() -> ReflectionTestUtils.invokeMethod(withKey(CLIENT_ID, secret.toJSONString(), "HS256"), "validate"))
                .hasMessageContaining("must be an EC or RSA key");
    }

    @Test
    @DisplayName("an RSA key signs with RS256 or PS256, and a key without kid gets its thumbprint as kid")
    void acceptedKeySettings() throws Exception {
        RSAKey withoutKid = new RSAKeyGenerator(2048).generate();
        for (String alg : new String[]{"RS256", "PS256"}) {
            IdentityProviderConfig config = withKey(CLIENT_ID, withoutKid.toJSONString(), alg);
            ReflectionTestUtils.invokeMethod(config, "validate");
            assertThat(config.usesPrivateKeyJwt()).isTrue();
            @SuppressWarnings("unchecked")
            java.util.List<java.util.Map<String, Object>> keys =
                    (java.util.List<java.util.Map<String, Object>>) config.publicJwkSet().get("keys");
            assertThat(keys).hasSize(1);
            assertThat(keys.get(0).get("kid")).isEqualTo(withoutKid.computeThumbprint().toString());
            assertThat(keys.get(0)).doesNotContainKey("d");
        }
        ECKey ecWithoutKid = new ECKeyGenerator(Curve.P_256).generate();
        IdentityProviderConfig ec = withKey(CLIENT_ID, ecWithoutKid.toJSONString(), "ES256");
        ReflectionTestUtils.invokeMethod(ec, "validate");
        assertThat(((java.util.List<?>) ec.publicJwkSet().get("keys"))).hasSize(1);
        assertThat(Collections.singletonList(ec.getId())).containsExactly("kc");
    }
}
