package com.openbankproject.identityprovider.auth.controller;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import com.openbankproject.testsupport.IdTokens;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Arrays;
import java.util.LinkedHashSet;

import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.CLIENT_ID;
import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.CLIENT_TOKEN;
import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.IDP;
import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.OBP;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The checks the authorisation callback makes before it believes anything that came back through the
 * browser (state, c_hash, s_hash, at_hash, the consent status), and what the main page shows about the
 * consent in play: the UK v4.0.1 consent is read back live from OBP-API with Consent-Id and Hola's own
 * client token, and a failure to read it leaves the page usable.
 */
class CallbackChecksAndMainPageTest {

    private static final String CODE = "code-under-test";
    private static final String STATE = "state-under-test";
    private static final String NONCE = "nonce-under-test";
    private static final String UK_CONSENT = OBP + "/open-banking/v4.0.1/aisp/account-access-consents/uk4-consent";

    private static RSAKey providerKey;

    private IndexControllerFixture fixture;
    private MockMvc mockMvc;
    private MockHttpSession session;

    @BeforeAll
    static void keys() throws Exception {
        providerKey = new RSAKeyGenerator(2048).keyID("provider-key").generate();
    }

    @BeforeEach
    void setUp() {
        fixture = new IndexControllerFixture();
        ReflectionTestUtils.setField(fixture.provider, "idTokenKeys", new JWKSet(providerKey.toPublicJWK()));
        mockMvc = fixture.mockMvc();
        session = new MockHttpSession();
        SessionData.setState(session, STATE);
        SessionData.setNonce(session, NONCE);
        SessionData.setApiStandard(session, "OBP");
    }

    // ------------------------------------------------------------------------------ code callback

    @Test
    @DisplayName("a callback whose state is not this session's is refused before the id_token is looked at")
    void wrongState() throws Exception {
        fixture.server.expect(never(), anything());
        mockMvc.perform(get("/main.html").session(session)
                        .param("code", CODE).param("state", "another-state").param("id_token", "not-even-a-jwt"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "The request parameter [state] is not correct!"));
        assertThat(SessionData.getCode(session)).isNull();
        fixture.server.verify();
    }

    @Test
    @DisplayName("an id_token that does not hash the code, the state or the access token it came with is refused")
    void hashesMustMatch() throws Exception {
        IdTokens.Claims otherCode = claims("consent-1");
        otherCode.code = "another-code";
        callback(otherCode, null).andExpect(model().attribute("errorMsg", "The c_hash is not correct in id_token"));

        IdTokens.Claims otherState = claims("consent-1");
        otherState.state = "another-state";
        callback(otherState, null).andExpect(model().attribute("errorMsg", "The s_hash is not correct in id_token"));

        IdTokens.Claims otherAccessToken = claims("consent-1");
        otherAccessToken.accessToken = "another-access-token";
        callback(otherAccessToken, "psu-access-token")
                .andExpect(model().attribute("errorMsg", "The at_hash is not correct in id_token"));

        IdTokens.Claims noAccessTokenHash = claims("consent-1");
        callback(noAccessTokenHash, "psu-access-token")
                .andExpect(model().attribute("errorMsg", "The at_hash is not correct in id_token"));

        assertThat(SessionData.getConsentId(session)).isNull();
        assertThat(SessionData.getCode(session)).isNull();
        assertThat(SessionData.getIdToken(session)).isNull();
    }

    @Test
    @DisplayName("with every hash right the consent and the id_token are kept, and the PSU's token is not")
    void hashesMatch() throws Exception {
        IdTokens.Claims claims = claims("consent-1");
        claims.accessToken = "psu-access-token";
        callback(claims, "psu-access-token").andExpect(redirectedUrl("/main"));

        assertThat(SessionData.getConsentId(session)).isEqualTo("consent-1");
        assertThat(SessionData.getCode(session)).isEqualTo(CODE);
        assertThat(SessionData.getIdToken(session)).isNotBlank();
        assertThat(SessionData.getAccessToken(session)).isNull();
    }

    @Test
    @DisplayName("an expired id_token is refused with the reason")
    void expiredIdToken() throws Exception {
        IdTokens.Claims claims = claims("consent-1");
        claims.expiration = new java.util.Date(System.currentTimeMillis() - 3_600_000);
        callback(claims, null)
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", containsString("The id_token could not be verified")));
        assertThat(SessionData.getConsentId(session)).isNull();
    }

    // --------------------------------------------------------------------------- consent callback

    @Test
    @DisplayName("a consent callback reporting anything but ACCEPTED or VALID is shown as not approved")
    void consentNotApproved() throws Exception {
        for (String status : new String[]{"REJECTED", "received", ""}) {
            mockMvc.perform(get("/main.html").session(session).param("consent_id", "c").param("consent_status", status)
                            .param("state", STATE))
                    .andExpect(view().name("error"))
                    .andExpect(model().attribute("errorMsg", "Consent was not approved. Status: " + status));
        }
        assertThat(SessionData.getConsentId(session)).isNull();
    }

    @Test
    @DisplayName("a consent callback with status VALID is accepted like ACCEPTED")
    void consentValid() throws Exception {
        SessionData.setApiStandard(session, "UKOpenBanking");
        SessionData.setConsentId(session, "uk-consent");
        mockMvc.perform(get("/main.html").session(session).param("consent_id", "uk-consent").param("consent_status", "VALID")
                        .param("state", STATE))
                .andExpect(redirectedUrl("/main"));
        assertThat(SessionData.getConsentId(session)).isEqualTo("uk-consent");
    }

    @Test
    @DisplayName("an OBP consent request whose consent OBP-API reports as AUTHORISED or VALID is accepted")
    void consentOfRequestStatuses() throws Exception {
        SessionData.setConsentRequestId(session, "cr-1");
        for (String status : new String[]{"AUTHORISED", "valid"}) {
            fixture.server.reset();
            fixture.expectClientToken();
            fixture.server.expect(requestTo(OBP + "/obp/v5.1.0/consumer/consent-requests/cr-1/consents"))
                    .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                    .andRespond(withSuccess("{\"consent_id\":\"consent-of-request\",\"status\":\"" + status + "\"}",
                            MediaType.APPLICATION_JSON));
            mockMvc.perform(get("/main.html").session(session).param("consent_id", "consent-of-request")
                            .param("consent_status", "ACCEPTED").param("state", STATE))
                    .andExpect(redirectedUrl("/main"));
            fixture.server.verify();
        }

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(requestTo(OBP + "/obp/v5.1.0/consumer/consent-requests/cr-1/consents"))
                .andRespond(withSuccess("null", MediaType.APPLICATION_JSON));
        SessionData.setConsentId(session, null);
        mockMvc.perform(get("/main.html").session(session).param("consent_id", "consent-of-request")
                        .param("consent_status", "ACCEPTED").param("state", STATE))
                .andExpect(view().name("error"));
        assertThat(SessionData.getConsentId(session)).isNull();
    }

    // -------------------------------------------------------------------------------- main page

    @Test
    @DisplayName("the main page names the flow, the consent and the consent request held in the session")
    void mainPageModel() throws Exception {
        SessionData.setConsentId(session, "consent-1");
        SessionData.setConsentRequestId(session, "cr-1");
        session.setAttribute("validFrom", "2026-12-02");
        fixture.server.expect(never(), anything());

        mockMvc.perform(get("/main").session(session))
                .andExpect(view().name("main"))
                .andExpect(model().attribute("apiStandard", "OBP"))
                .andExpect(model().attribute("consentId", "consent-1"))
                .andExpect(model().attribute("consentRequestId", "cr-1"))
                .andExpect(model().attribute("validFrom", "2026-12-02"))
                .andExpect(model().attribute("obpBaseUrl", OBP))
                .andExpect(model().attribute("showBankLogo", "false"))
                .andExpect(model().attributeDoesNotExist("ukConsentId"));
        fixture.server.verify();
    }

    @Test
    @DisplayName("UK v4.0.1: the live consent is read with Consent-Id and Hola's token, its permissions listed once each")
    void ukV401ConsentInfo() throws Exception {
        SessionData.setApiStandard(session, "UKOpenBankingV401");
        SessionData.setConsentId(session, "uk4-consent");
        fixture.expectClientToken();
        fixture.server.expect(requestTo(UK_CONSENT))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Consent-Id", "uk4-consent"))
                .andExpect(header("Consumer-Key", CLIENT_ID))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andRespond(withSuccess("{\"Data\":{\"Status\":\"Authorised\",\"ExpirationDateTime\":\"2027-01-31T10:20:30Z\","
                        + "\"Permissions\":[\"ReadAccountsBasic\",\"ReadBalances\",\"ReadAccountsBasic\",\"ReadBalances\"]}}",
                        MediaType.APPLICATION_JSON));

        mockMvc.perform(get("/main").session(session))
                .andExpect(view().name("main"))
                .andExpect(model().attribute("ukConsentId", "uk4-consent"))
                .andExpect(model().attribute("ukConsentStatus", "Authorised"))
                .andExpect(model().attribute("ukConsentExpiration", "2027-01-31T10:20:30Z"))
                .andExpect(model().attribute("ukConsentPermissions",
                        new LinkedHashSet<>(Arrays.asList("ReadAccountsBasic", "ReadBalances"))))
                .andExpect(model().attribute("ukConsentPermissionsCsv", "ReadAccountsBasic,ReadBalances"))
                .andExpect(model().attributeDoesNotExist("ukConsentError"));
        fixture.server.verify();
    }

    @Test
    @DisplayName("UK v4.0.1: permissions that are not a list are shown as they came, and missing ones as nothing")
    void ukV401OddPermissions() throws Exception {
        SessionData.setApiStandard(session, "UKOpenBankingV401");
        SessionData.setConsentId(session, "uk4-consent");
        fixture.expectClientToken();
        fixture.server.expect(requestTo(UK_CONSENT)).andRespond(withSuccess(
                "{\"Data\":{\"Status\":\"Authorised\",\"Permissions\":\"ReadBalances\"}}", MediaType.APPLICATION_JSON));
        mockMvc.perform(get("/main").session(session))
                .andExpect(model().attribute("ukConsentPermissions", "ReadBalances"))
                .andExpect(model().attribute("ukConsentPermissionsCsv", "ReadBalances"))
                .andExpect(model().attribute("ukConsentExpiration", "null"));

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(requestTo(UK_CONSENT)).andRespond(withSuccess(
                "{\"Data\":{\"Status\":\"AwaitingAuthorisation\"}}", MediaType.APPLICATION_JSON));
        mockMvc.perform(get("/main").session(session))
                .andExpect(model().attribute("ukConsentStatus", "AwaitingAuthorisation"))
                .andExpect(model().attributeDoesNotExist("ukConsentPermissions"))
                .andExpect(model().attribute("ukConsentPermissionsCsv", ""));
    }

    @Test
    @DisplayName("UK v4.0.1: a consent OBP-API will not show leaves the page up with the reason, and no consent asks nothing")
    void ukV401ConsentInfoUnavailable() throws Exception {
        SessionData.setApiStandard(session, "UKOpenBankingV401");
        SessionData.setConsentId(session, "uk4-consent");
        fixture.expectClientToken();
        fixture.server.expect(requestTo(UK_CONSENT)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        mockMvc.perform(get("/main").session(session))
                .andExpect(view().name("main"))
                .andExpect(model().attribute("ukConsentError", containsString("403")))
                .andExpect(model().attributeDoesNotExist("ukConsentStatus"));
        fixture.server.verify();

        fixture.server.reset();
        fixture.server.expect(requestTo(IDP + "/token")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        mockMvc.perform(get("/main").session(session))
                .andExpect(view().name("main"))
                .andExpect(model().attribute("ukConsentError", containsString("401")));

        fixture.server.reset();
        fixture.server.expect(never(), anything());
        SessionData.setConsentId(session, null);
        mockMvc.perform(get("/main").session(session))
                .andExpect(view().name("main"))
                .andExpect(model().attribute("ukConsentId", (Object) null))
                .andExpect(model().attributeDoesNotExist("ukConsentError"));
        fixture.server.verify();
    }

    // -------------------------------------------------------------------------------- helpers

    private IdTokens.Claims claims(String consentId) {
        IdTokens.Claims claims = new IdTokens.Claims();
        claims.issuer = IDP;
        claims.clientId = CLIENT_ID;
        claims.nonce = NONCE;
        claims.code = CODE;
        claims.state = STATE;
        claims.consentId = consentId;
        return claims;
    }

    private ResultActions callback(IdTokens.Claims claims, String accessToken) throws Exception {
        org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request = get("/main.html")
                .session(session).param("code", CODE).param("state", STATE)
                .param("id_token", IdTokens.sign(providerKey, claims));
        if (accessToken != null) {
            request.param("access_token", accessToken);
        }
        return mockMvc.perform(request);
    }
}
