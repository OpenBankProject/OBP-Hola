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
import com.openbankproject.identityprovider.auth.IdentityProviders;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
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
    private static final String CREATE_CONSENT_REQUEST_URL = "http://obp.test/obp/v5.1.0/consumer/consent-requests";
    private static final String CREATE_VRP_CONSENT_REQUEST_URL = "http://obp.test/obp/v5.1.0/consumer/vrp-consent-requests";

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
        wellKnown.authorizationEndpoint = ISSUER + "/auth";

        IdentityProviderConfig identityProvider = new IdentityProviderConfig();
        ReflectionTestUtils.setField(identityProvider, "clientId", CLIENT_ID);
        ReflectionTestUtils.setField(identityProvider, "redirectUri", "http://hola.test/main.html");
        ReflectionTestUtils.setField(identityProvider, "clientSecret", "test-client-secret");
        ReflectionTestUtils.setField(identityProvider, "openIDConfiguration", wellKnown);
        ReflectionTestUtils.setField(identityProvider, "restTemplate", restTemplate);
        // the provider's JWKS, as if already fetched from jwks_uri
        ReflectionTestUtils.setField(identityProvider, "idTokenKeys", new JWKSet(providerKey.toPublicJWK()));

        IndexController controller = new IndexController();
        ReflectionTestUtils.setField(controller, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(controller, "identityProviders",
                new IdentityProviders(java.util.Collections.singletonList(identityProvider)));
        ReflectionTestUtils.setField(controller, "getConsentByConsentRequestId", CONSENT_REQUEST_URL);
        ReflectionTestUtils.setField(controller, "createConsentRequest", CREATE_CONSENT_REQUEST_URL);
        ReflectionTestUtils.setField(controller, "createConsentRequestVrp", CREATE_VRP_CONSENT_REQUEST_URL);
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
    @DisplayName("the same callback a second time (browser Back) goes to the main page and changes nothing")
    void repeatedCallbackGoesToTheMainPage() throws Exception {
        SessionData.setApiStandard(session, "OBP");
        String idToken = idToken(providerKey, "consent-from-id-token", CLIENT_ID, NONCE);
        callback(idToken).andExpect(redirectedUrl("/main"));

        // There is no "accounts" page: answering with that view name ended in a template error.
        callback(idToken(otherKey, "someone-elses-consent", CLIENT_ID, NONCE)).andExpect(redirectedUrl("/main"));

        outbound.verify();
        assertEquals("consent-from-id-token", SessionData.getConsentId(session));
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

    @Test
    @DisplayName("an OBP consent request lodged through the form is completed from OBP-API when the id_token has no consent_id")
    void obpConsentRequestFlowIsCompletedWithoutConsentIdInTheIdToken() throws Exception {
        outbound.expect(requestTo(CREATE_CONSENT_REQUEST_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"consent_request_id\":\"" + CONSENT_REQUEST_ID + "\"}", MediaType.APPLICATION_JSON));
        expectConsentOfTheRequest();

        mockMvc.perform(post("/request_consents_obp").session(session)
                .param("bank", "bank-1").param("time_to_live_in_seconds", "3600")
                .param("valid_from", "2026-12-02T10:00:00").param("everything_indicator", "true")
                .param("permission_routing_scheme", "").param("permission_routing_address", "")
                .param("permission_view_id", "").param("permission_routing_scheme_2", "")
                .param("permission_routing_address_2", "").param("permission_view_id_2", ""))
                .andExpect(status().is3xxRedirection());

        returnFromTheProviderWithoutConsentId();
    }

    @Test
    @DisplayName("a VRP consent request lodged through the form is completed from OBP-API when the id_token has no consent_id")
    void vrpConsentRequestFlowIsCompletedWithoutConsentIdInTheIdToken() throws Exception {
        outbound.expect(requestTo(CREATE_VRP_CONSENT_REQUEST_URL))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"consent_request_id\":\"" + CONSENT_REQUEST_ID + "\"}", MediaType.APPLICATION_JSON));
        expectConsentOfTheRequest();

        mockMvc.perform(post("/request_consents_obp_vrp").session(session)
                .param("bank", "bank-1").param("time_to_live_in_seconds", "3600")
                .param("valid_from", "2026-12-02T10:00:00")
                .param("email", "psu@example.com").param("phone_number", "+490000000000")
                .param("from_bank_routing_scheme", "OBP").param("from_bank_routing_address", "bank-1")
                .param("from_routing_scheme", "OBP").param("from_routing_address", "from-account")
                .param("to_bank_routing_scheme", "OBP").param("to_bank_routing_address", "bank-1")
                .param("to_branch_routing_scheme", "").param("to_branch_routing_address", "")
                .param("to_routing_scheme", "OBP").param("to_routing_address", "to-account")
                .param("counterparty_name", "Payee").param("currency", "EUR")
                .param("max_single_amount", "10").param("max_monthly_amount", "100")
                .param("max_yearly_amount", "1000").param("max_number_of_monthly_transactions", "1")
                .param("max_number_of_yearly_transactions", "12").param("max_total_amount", "1000")
                .param("max_number_of_transactions", "12"))
                .andExpect(status().is3xxRedirection());

        returnFromTheProviderWithoutConsentId();
    }

    @Test
    @DisplayName("a consent callback without this session's state is refused and changes nothing")
    void consentCallbackWithoutStateIsRefused() throws Exception {
        SessionData.setApiStandard(session, "OBP");
        SessionData.setConsentRequestId(session, CONSENT_REQUEST_ID);
        SessionData.setConsentId(session, "the-psus-consent");

        consentCallback("attackers-consent", null).andExpect(view().name("error"));
        consentCallback("attackers-consent", "another-state").andExpect(view().name("error"));

        outbound.verify();
        assertEquals("the-psus-consent", SessionData.getConsentId(session));
    }

    @Test
    @DisplayName("a UK consent callback naming a consent other than the one lodged is refused")
    void ukConsentCallbackCannotSwapTheConsent() throws Exception {
        SessionData.setApiStandard(session, "UKOpenBankingV401");
        SessionData.setConsentId(session, "lodged-consent");

        consentCallback("another-consent", STATE).andExpect(view().name("error"));
        assertEquals("lodged-consent", SessionData.getConsentId(session));

        consentCallback("lodged-consent", STATE).andExpect(redirectedUrl("/main"));
        assertEquals("lodged-consent", SessionData.getConsentId(session));
    }

    @Test
    @DisplayName("an OBP consent callback is accepted only for the consent OBP-API made from this session's request")
    void obpConsentCallbackMustBeTheConsentOfTheRequest() throws Exception {
        SessionData.setApiStandard(session, "OBP");
        SessionData.setConsentRequestId(session, CONSENT_REQUEST_ID);
        expectConsentOfTheRequest();
        consentCallback("attackers-consent", STATE).andExpect(view().name("error"));
        outbound.verify();
        assertNull(SessionData.getConsentId(session));

        outbound.reset();
        expectConsentOfTheRequest();
        consentCallback("consent-of-request", STATE).andExpect(redirectedUrl("/main"));
        outbound.verify();
        assertEquals("consent-of-request", SessionData.getConsentId(session));
    }

    @Test
    @DisplayName("an OBP consent callback in a session that lodged no consent request is refused")
    void obpConsentCallbackWithoutAConsentRequestIsRefused() throws Exception {
        SessionData.setApiStandard(session, "OBP");

        consentCallback("some-consent", STATE).andExpect(view().name("error"));

        outbound.verify();
        assertNull(SessionData.getConsentId(session));
    }

    /** The legacy return from OBP-OIDC: consent_status and consent_id, and the state Hola sent. */
    private org.springframework.test.web.servlet.ResultActions consentCallback(String consentId, String state) throws Exception {
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request = get("/main.html")
                .param("consent_status", "ACCEPTED").param("consent_id", consentId).session(session);
        if (state != null) {
            request.param("state", state);
        }
        return mockMvc.perform(request);
    }

    private void expectConsentOfTheRequest() {
        outbound.expect(requestTo(CONSENT_REQUEST_URL.replace("CONSENT_REQUEST_ID", CONSENT_REQUEST_ID)))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andRespond(withSuccess("{\"consent_id\":\"consent-of-request\",\"status\":\"ACCEPTED\"}", MediaType.APPLICATION_JSON));
    }

    /** The provider (Keycloak) sends the PSU back with this session's state and nonce, and no consent_id. */
    private void returnFromTheProviderWithoutConsentId() throws Exception {
        String state = SessionData.getState(session);
        String idToken = idToken(providerKey, null, CLIENT_ID, SessionData.getNonce(session), state);
        mockMvc.perform(get("/main.html")
                .param("code", CODE).param("id_token", idToken).param("state", state)
                .session(session))
                .andExpect(redirectedUrl("/main"));

        outbound.verify();
        assertEquals("consent-of-request", SessionData.getConsentId(session));
        assertNull(SessionData.getAccessToken(session));
    }

    private org.springframework.test.web.servlet.ResultActions callback(String idToken) throws Exception {
        return mockMvc.perform(get("/main.html")
                .param("code", CODE).param("id_token", idToken).param("state", STATE)
                .session(session));
    }

    /** An OBP-OIDC style id_token: the client is named in azp. */
    private static String idToken(RSAKey key, String consentId, String azp, String nonce) throws Exception {
        return idToken(key, consentId, azp, nonce, STATE);
    }

    private static String idToken(RSAKey key, String consentId, String azp, String nonce, String state) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER)
                .subject("psu")
                .audience("http://psu-provider.test")
                .claim("azp", azp)
                .claim("nonce", nonce)
                .expirationTime(new Date(System.currentTimeMillis() + 300_000))
                .claim("c_hash", halfHash(CODE))
                .claim("s_hash", halfHash(state));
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
