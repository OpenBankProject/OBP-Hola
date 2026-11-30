package com.openbankproject.identityprovider.auth.controller;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

/**
 * What Hola does when the identity provider sends the PSU back with code, id_token and state.
 *
 * Hola only ever uses the consent to read the PSU's data. So on every flow, and with every identity
 * provider, the callback must stop once the id_token checks out: no token request for the PSU's
 * access token, and no call made with one. The RestTemplate here has no expectations, so any
 * outbound request at all fails the test.
 */
class AuthorisationCallbackTest {

    private static final String CODE = "code-under-test";
    private static final String STATE = "state-under-test";

    private MockMvc mockMvc;
    private MockRestServiceServer outbound;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        outbound = MockRestServiceServer.bindTo(restTemplate).build();

        WellKnown wellKnown = new WellKnown();
        wellKnown.tokenEndpoint = "http://idp.test/token";

        IndexController controller = new IndexController();
        ReflectionTestUtils.setField(controller, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(controller, "openIDConfiguration", wellKnown);
        ReflectionTestUtils.setField(controller, "clientId", "test-client-id");
        ReflectionTestUtils.setField(controller, "redirectUri", "http://hola.test/main.html");
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();

        session = new MockHttpSession();
        SessionData.setState(session, STATE);
        SessionData.setCodeVerifier(session, "verifier-under-test");
    }

    @Test
    @DisplayName("the OBP flow takes its consent from the id_token and never asks for an access token")
    void obpFlowUsesTheConsentOnly() throws Exception {
        SessionData.setApiStandard(session, "OBP");
        String idToken = idToken("consent-from-id-token");

        mockMvc.perform(get("/main.html")
                        .param("code", CODE).param("id_token", idToken).param("state", STATE)
                        .session(session))
                .andExpect(redirectedUrl("/main"));

        outbound.verify();
        assertEquals("consent-from-id-token", SessionData.getConsentId(session));
        assertNull(SessionData.getAccessToken(session));
        assertNull(SessionData.getUserInfo(session));
        assertEquals(idToken, SessionData.getIdToken(session));
    }

    @Test
    @DisplayName("an id_token without consent_id does not wipe the consent a UK flow already lodged")
    void lodgedConsentSurvivesAnIdTokenWithoutConsentId() throws Exception {
        SessionData.setApiStandard(session, "UKOpenBanking");
        SessionData.setConsentId(session, "lodged-consent");

        mockMvc.perform(get("/main.html")
                        .param("code", CODE).param("id_token", idToken(null)).param("state", STATE)
                        .session(session))
                .andExpect(redirectedUrl("/main"));

        outbound.verify();
        assertEquals("lodged-consent", SessionData.getConsentId(session));
        assertNull(SessionData.getAccessToken(session));
    }

    private static String idToken(String consentId) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .subject("psu")
                .claim("c_hash", halfHash(CODE))
                .claim("s_hash", halfHash(STATE));
        if (consentId != null) {
            claims.claim("consent_id", consentId);
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
        jwt.sign(new MACSigner(new byte[32]));
        return jwt.serialize();
    }

    private static String halfHash(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(digest, digest.length / 2));
    }
}
