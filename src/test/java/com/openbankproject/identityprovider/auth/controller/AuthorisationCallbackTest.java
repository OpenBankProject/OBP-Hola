package com.openbankproject.identityprovider.auth.controller;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * What Hola does when the identity provider sends the PSU back with code, id_token and state.
 *
 * Hola only ever uses the consent to read the PSU's data. So on every flow, and with every identity
 * provider, the callback must stop once the id_token checks out: no token request for the PSU's
 * access token, and no call made with one. The RestTemplate has no expectations, so any outbound
 * request at all fails the test.
 *
 * The id_token decides which consent the data calls present, and it arrives through the browser, so
 * it must be verified -- signature, issuer, audience, nonce -- before its consent_id is believed.
 */
class AuthorisationCallbackTest {

    private static final String ISSUER = "http://idp.test/realms/obp";
    private static final String CLIENT_ID = "test-client-id";
    private static final String CODE = "code-under-test";
    private static final String STATE = "state-under-test";
    private static final String NONCE = "nonce-under-test";
    private static final String CONSENT_REQUEST_ID = "consent-request-under-test";
    private static final String CONSENT_REQUEST_URL = "http://obp.test/obp/v5.1.0/consumer/consent-requests/CONSENT_REQUEST_ID/consents";
    private static final String CLIENT_TOKEN = "hola-client-credentials-token";

    private static RSAKey providerKey;
    private static RSAKey otherKey;

    private MockMvc mockMvc;
    private MockRestServiceServer outbound;
    private MockHttpSession session;

    @BeforeAll
    static void keys() throws Exception {
        providerKey = new RSAKeyGenerator(2048).keyID("provider-key").generate();
        otherKey = new RSAKeyGenerator(2048).keyID("provider-key").generate(); // same kid, different key
    }

    @BeforeEach
    void setUp() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        outbound = MockRestServiceServer.bindTo(restTemplate).build();

        WellKnown wellKnown = new WellKnown();
        wellKnown.issuer = ISSUER;
        wellKnown.tokenEndpoint = ISSUER + "/token";

        IdentityProviderConfig identityProvider = new IdentityProviderConfig();
        ReflectionTestUtils.setField(identityProvider, "clientId", CLIENT_ID);
        ReflectionTestUtils.setField(identityProvider, "clientSecret", "test-client-secret");
        ReflectionTestUtils.setField(identityProvider, "openIDConfiguration", wellKnown);
        ReflectionTestUtils.setField(identityProvider, "restTemplate", restTemplate);
        // the provider's JWKS, as if already fetched from jwks_uri
        ReflectionTestUtils.setField(identityProvider, "idTokenKeys", new JWKSet(providerKey.toPublicJWK()));

        IndexController controller = new IndexController();
        ReflectionTestUtils.setField(controller, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(controller, "openIDConfiguration", wellKnown);
        ReflectionTestUtils.setField(controller, "identityProviderConfig", identityProvider);
        ReflectionTestUtils.setField(controller, "clientId", CLIENT_ID);
        ReflectionTestUtils.setField(controller, "redirectUri", "http://hola.test/main.html");
        ReflectionTestUtils.setField(controller, "getConsentByConsentRequestId", CONSENT_REQUEST_URL);
        controller = Mockito.spy(controller);
        Mockito.doReturn(CLIENT_TOKEN).when(controller).getClientCredentialsToken();
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        session = new MockHttpSession();
        SessionData.setState(session, STATE);
        SessionData.setNonce(session, NONCE);
        SessionData.setCodeVerifier(session, "verifier-under-test");
    }

    @Test
    @DisplayName("the OBP flow takes its consent from a verified id_token and never asks for an access token")
    void obpFlowUsesTheConsentOnly() throws Exception {
        SessionData.setApiStandard(session, "OBP");
        String idToken = idToken(providerKey, "consent-from-id-token", CLIENT_ID, NONCE);

        callback(idToken).andExpect(redirectedUrl("/main"));

        outbound.verify();
        assertEquals("consent-from-id-token", SessionData.getConsentId(session));
        assertNull(SessionData.getAccessToken(session));
        assertEquals(idToken, SessionData.getIdToken(session));
    }

    @Test
    @DisplayName("an id_token without consent_id does not wipe the consent a UK flow already lodged")
    void lodgedConsentSurvivesAnIdTokenWithoutConsentId() throws Exception {
        SessionData.setApiStandard(session, "UKOpenBanking");
        SessionData.setConsentId(session, "lodged-consent");

        callback(idToken(providerKey, null, CLIENT_ID, NONCE)).andExpect(redirectedUrl("/main"));

        outbound.verify();
        assertEquals("lodged-consent", SessionData.getConsentId(session));
        assertNull(SessionData.getAccessToken(session));
    }

    @Test
    @DisplayName("an id_token not signed by the provider is refused, and its consent_id is not used")
    void forgedIdTokenIsRefused() throws Exception {
        SessionData.setApiStandard(session, "OBP");

        callback(idToken(otherKey, "someone-elses-consent", CLIENT_ID, NONCE)).andExpect(view().name("error"));

        assertNull(SessionData.getConsentId(session));
    }

    @Test
    @DisplayName("an id_token for another client, or another session's nonce, is refused")
    void wrongAudienceOrNonceIsRefused() throws Exception {
        SessionData.setApiStandard(session, "OBP");

        callback(idToken(providerKey, "consent-a", "another-client", NONCE)).andExpect(view().name("error"));
        callback(idToken(providerKey, "consent-b", CLIENT_ID, "another-nonce")).andExpect(view().name("error"));

        assertNull(SessionData.getConsentId(session));
    }

    @Test
    @DisplayName("a UK id_token naming a different consent than the one lodged is refused")
    void ukConsentCannotBeSwapped() throws Exception {
        SessionData.setApiStandard(session, "UKOpenBankingV401");
        SessionData.setConsentId(session, "lodged-consent");

        callback(idToken(providerKey, "another-consent", CLIENT_ID, NONCE)).andExpect(view().name("error"));

        assertEquals("lodged-consent", SessionData.getConsentId(session));
    }

    @Test
    @DisplayName("an OBP id_token without consent_id is completed from the consent request, read with Hola's own token")
    void consentOfTheRequestIsReadWhenTheProviderDoesNotEchoIt() throws Exception {
        SessionData.setApiStandard(session, "OBP");
        SessionData.setConsentRequestId(session, CONSENT_REQUEST_ID);
        outbound.expect(requestTo(CONSENT_REQUEST_URL.replace("CONSENT_REQUEST_ID", CONSENT_REQUEST_ID)))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andRespond(withSuccess("{\"consent_id\":\"consent-of-request\",\"status\":\"ACCEPTED\"}", MediaType.APPLICATION_JSON));

        callback(idToken(providerKey, null, CLIENT_ID, NONCE)).andExpect(redirectedUrl("/main"));

        outbound.verify();
        assertEquals("consent-of-request", SessionData.getConsentId(session));
        assertNull(SessionData.getAccessToken(session));
    }

    @Test
    @DisplayName("a consent request the PSU has not approved gives no consent")
    void unapprovedConsentRequestIsRefused() throws Exception {
        SessionData.setApiStandard(session, "OBP");
        SessionData.setConsentRequestId(session, CONSENT_REQUEST_ID);
        outbound.expect(requestTo(CONSENT_REQUEST_URL.replace("CONSENT_REQUEST_ID", CONSENT_REQUEST_ID)))
                .andRespond(withSuccess("{\"consent_id\":\"consent-of-request\",\"status\":\"INITIATED\"}", MediaType.APPLICATION_JSON));

        callback(idToken(providerKey, null, CLIENT_ID, NONCE)).andExpect(view().name("error"));

        assertNull(SessionData.getConsentId(session));
    }

    @Test
    @DisplayName("a consent request OBP-API cannot answer gives no consent")
    void unreadableConsentRequestIsRefused() throws Exception {
        SessionData.setApiStandard(session, "OBP");
        SessionData.setConsentRequestId(session, CONSENT_REQUEST_ID);
        outbound.expect(requestTo(CONSENT_REQUEST_URL.replace("CONSENT_REQUEST_ID", CONSENT_REQUEST_ID)))
                .andRespond(withServerError());

        callback(idToken(providerKey, null, CLIENT_ID, NONCE)).andExpect(view().name("error"));

        assertNull(SessionData.getConsentId(session));
    }

    @Test
    @DisplayName("the id_token's consent_id is used as is, and the consent request is not looked up")
    void consentFromTheIdTokenIsNotLookedUp() throws Exception {
        SessionData.setApiStandard(session, "OBP");
        SessionData.setConsentRequestId(session, CONSENT_REQUEST_ID);

        callback(idToken(providerKey, "consent-from-id-token", CLIENT_ID, NONCE)).andExpect(redirectedUrl("/main"));

        outbound.verify();
        assertEquals("consent-from-id-token", SessionData.getConsentId(session));
    }

    private org.springframework.test.web.servlet.ResultActions callback(String idToken) throws Exception {
        return mockMvc.perform(get("/main.html")
                .param("code", CODE).param("id_token", idToken).param("state", STATE)
                .session(session));
    }

    /** An OBP-OIDC style id_token: the client is named in azp. */
    private static String idToken(RSAKey key, String consentId, String azp, String nonce) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject("psu")
                .audience("http://psu-provider.test")
                .claim("azp", azp)
                .claim("nonce", nonce)
                .expirationTime(new Date(System.currentTimeMillis() + 300_000))
                .claim("c_hash", halfHash(CODE))
                .claim("s_hash", halfHash(STATE));
        if (consentId != null) {
            claims.claim("consent_id", consentId);
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims.build());
        jwt.sign(new RSASSASigner(key));
        return jwt.serialize();
    }

    private static String halfHash(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest, digest.length / 2));
    }
}
