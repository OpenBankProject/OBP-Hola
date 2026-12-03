package com.openbankproject.identityprovider.auth.controller;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.SignedJWT;
import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import com.openbankproject.identityprovider.auth.util.PKCEUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.CLIENT_ID;
import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.CLIENT_TOKEN;
import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.ENCODED_REDIRECT_URI;
import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.IDP;
import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.OBP;
import static com.openbankproject.identityprovider.auth.controller.IndexControllerFixture.REDIRECT_URI;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.instanceOf;
import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * Submitting a consent form: Hola lodges the consent (UK, Berlin Group) or consent request (OBP, VRP)
 * at OBP-API with its own client-credentials token, then sends the browser to the identity provider
 * (or, for Berlin Group, to the bank's SCA page) with everything the callback will check later kept in
 * the session. And when OBP-API or the provider refuses, the PSU gets an error page that says why.
 */
class ConsentRequestsTest {

    private static final String UK31 = OBP + "/open-banking/v3.1/account-access-consents";
    private static final String UK401 = OBP + "/open-banking/v4.0.1/aisp/account-access-consents";
    private static final String BG = OBP + "/berlin-group/v1.3/consents";
    private static final String OBP_REQUEST = OBP + "/obp/v5.1.0/consumer/consent-requests";
    private static final String VRP_REQUEST = OBP + "/obp/v5.1.0/consumer/vrp-consent-requests";
    private static final String SCA = "http://portal.test/confirm-consent/bg-consent";

    private IndexControllerFixture fixture;
    private MockMvc mockMvc;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        fixture = new IndexControllerFixture();
        mockMvc = fixture.mockMvc();
        session = new MockHttpSession();
    }

    // ------------------------------------------------------------------------------- UK v3.1 / v4.0.1

    @Test
    @DisplayName("UK v3.1: the consent is lodged with Hola's token and the PSU is sent to the provider with PKCE")
    void ukV31Consent() throws Exception {
        fixture.expectClientToken();
        fixture.server.expect(requestTo(UK31))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andExpect(jsonPath("$.Data.Permissions[0]").value("ReadAccountsBasic"))
                .andExpect(jsonPath("$.Data.Permissions[1]").value("ReadBalances"))
                .andExpect(jsonPath("$.Data.BankId").value("bank-1"))
                .andExpect(jsonPath("$.Data.TransactionFromDateTime").value("2026-01-01T08:00:00Z"))
                .andExpect(jsonPath("$.Data.TransactionToDateTime").value("2026-12-31T23:59:59Z"))
                .andExpect(jsonPath("$.Data.ExpirationDateTime").value("2027-01-31T10:20:30Z"))
                .andExpect(jsonPath("$.Risk").value(""))
                .andRespond(withSuccess("{\"Data\":{\"ConsentId\":\"uk31-consent\"}}", MediaType.APPLICATION_JSON));

        String location = redirect(ukForm("/request_consents"));

        fixture.server.verify();
        Map<String, String> query = query(location, IDP + "/auth");
        assertThat(query).containsEntry("client_id", CLIENT_ID)
                .containsEntry("response_type", "code+id_token")
                .containsEntry("scope", "openid+offline+ReadAccountsBasic+ReadBalances")
                .containsEntry("redirect_uri", ENCODED_REDIRECT_URI)
                .containsEntry("consent_id", "uk31-consent")
                .containsEntry("bank_id", "bank-1")
                .containsEntry("api_standard", "UKOpenBanking")
                .containsEntry("code_challenge_method", "S256")
                .doesNotContainKey("request");
        assertSessionMatches(query);
        assertThat(SessionData.getApiStandard(session)).isEqualTo("UKOpenBanking");
        assertThat(SessionData.getConsentId(session)).isEqualTo("uk31-consent");
    }

    @Test
    @DisplayName("UK v4.0.1: the consent goes to the v4.0.1 endpoint and the bank is remembered for the main page")
    void ukV401Consent() throws Exception {
        fixture.expectClientToken();
        fixture.server.expect(requestTo(UK401))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andRespond(withSuccess("{\"Data\":{\"ConsentId\":\"uk4-consent\"}}", MediaType.APPLICATION_JSON));

        Map<String, String> query = query(redirect(ukForm("/request_consents_uk4")), IDP + "/auth");

        fixture.server.verify();
        assertThat(query).containsEntry("api_standard", "UKOpenBankingV401").containsEntry("consent_id", "uk4-consent");
        assertSessionMatches(query);
        assertThat(SessionData.getBankId(session)).isEqualTo("bank-1");
        assertThat(SessionData.getConsentId(session)).isEqualTo("uk4-consent");
    }

    @Test
    @DisplayName("a permission set OBP-API refuses is shown with OBP's status and reason, and nothing is kept")
    void ukConsentRefused() throws Exception {
        for (String path : new String[]{"/request_consents", "/request_consents_uk4"}) {
            fixture.server.reset();
            fixture.expectClientToken();
            fixture.server.expect(requestTo(path.endsWith("uk4") ? UK401 : UK31))
                    .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                            .body("{\"code\":400,\"message\":\"OBP-35021: invalid permissions\"}"));
            mockMvc.perform(ukForm(path))
                    .andExpect(view().name("error"))
                    .andExpect(model().attribute("errorMsg",
                            "400 BAD_REQUEST Bad Request - {\"code\":400,\"message\":\"OBP-35021: invalid permissions\"}"));
            fixture.server.verify();
        }
        assertThat(SessionData.getConsentId(session)).isNull();
    }

    @Test
    @DisplayName("a refusal without a body is shown with its status alone")
    void ukConsentRefusedWithoutBody() throws Exception {
        fixture.expectClientToken();
        fixture.server.expect(requestTo(UK401)).andRespond(withStatus(HttpStatus.FORBIDDEN));
        mockMvc.perform(ukForm("/request_consents_uk4"))
                .andExpect(model().attribute("errorMsg", "403 FORBIDDEN Forbidden"));
    }

    @Test
    @DisplayName("when the provider will not issue Hola's token no consent is lodged and the refusal is shown")
    void clientTokenRefused() throws Exception {
        fixture.server.expect(requestTo(IDP + "/token"))
                .andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"invalid_client\"}"));
        fixture.server.expect(never(), requestTo(UK401));
        mockMvc.perform(ukForm("/request_consents_uk4"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "401 UNAUTHORIZED Unauthorized - {\"error\":\"invalid_client\"}"));
        fixture.server.verify();
    }

    @Test
    @DisplayName("an unexpected failure shows Internal Server Error, or the failure itself with show_unhandled_errors")
    void unexpectedFailure() throws Exception {
        fixture.expectClientToken();
        fixture.server.expect(requestTo(UK31)).andRespond(withSuccess("{\"Data\":null}", MediaType.APPLICATION_JSON));
        mockMvc.perform(ukForm("/request_consents"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "Internal Server Error"));

        ReflectionTestUtils.setField(fixture.controller, "showUnhandledErrors", true);
        fixture.server.reset();
        fixture.server.expect(requestTo(IDP + "/token")).andRespond(withException(new IOException("Connection refused")));
        mockMvc.perform(ukForm("/request_consents_uk4"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", instanceOf(org.springframework.web.client.ResourceAccessException.class)));
    }

    @Test
    @DisplayName("a provider authenticating Hola with private_key_jwt gets a client assertion and a signed request object")
    void privateKeyJwtProvider() throws Exception {
        ECKey key = new ECKeyGenerator(Curve.P_256).keyID("hola-key").generate();
        IdentityProviderConfig provider = new IdentityProviderConfig("kc", "Keycloak", IDP, CLIENT_ID, null,
                key.toJSONString(), "ES256", REDIRECT_URI, fixture.restTemplate);
        ReflectionTestUtils.invokeMethod(provider, "validate");
        ReflectionTestUtils.setField(provider, "openIDConfiguration",
                ReflectionTestUtils.getField(fixture.provider, "openIDConfiguration"));
        ReflectionTestUtils.setField(fixture.controller, "identityProviders", new IdentityProviders(Collections.singletonList(provider)));

        fixture.server.expect(requestTo(IDP + "/token"))
                .andExpect(content().string(containsString("client_assertion_type=urn%3Aietf%3Aparams%3Aoauth%3Aclient-assertion-type%3Ajwt-bearer")))
                .andExpect(content().string(containsString("client_assertion=ey")))
                .andRespond(withSuccess("{\"access_token\":\"" + CLIENT_TOKEN + "\"}", MediaType.APPLICATION_JSON));
        fixture.server.expect(requestTo(UK401))
                .andRespond(withSuccess("{\"Data\":{\"ConsentId\":\"uk4-consent\"}}", MediaType.APPLICATION_JSON));

        Map<String, String> query = query(redirect(ukForm("/request_consents_uk4")), IDP + "/auth");

        SignedJWT request = SignedJWT.parse(query.get("request"));
        assertThat(request.getJWTClaimsSet().getStringClaim("consent_id")).isEqualTo("uk4-consent");
        assertThat(request.getJWTClaimsSet().getStringClaim("redirect_uri")).isEqualTo(REDIRECT_URI);
        assertThat(request.getJWTClaimsSet().getStringClaim("state")).isEqualTo(SessionData.getState(session));
    }

    @Test
    @DisplayName("a form without any permission ticked never reaches the controller and gets a readable error page")
    void formWithoutPermission() throws Exception {
        fixture.server.expect(never(), anything());
        mockMvc.perform(post("/request_consents_uk4").session(session).param("bank", "bank-1")
                        .param("transaction_from_time", "2026-01-01T08:00:00").param("transaction_to_time", "2026-12-31T23:59:59")
                        .param("expiration_time", "2027-01-31T10:20:30"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", containsString("make sure at least one is selected")))
                .andExpect(model().attribute("obpBaseUrl", OBP));
        fixture.server.verify();
    }

    // ---------------------------------------------------------------------------------- Berlin Group

    @Test
    @DisplayName("Berlin Group: the consent names each IBAN, and the PSU goes to the bank's SCA page, not the provider")
    void berlinGroupConsent() throws Exception {
        fixture.expectClientToken();
        fixture.server.expect(requestTo(BG))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andExpect(header("TPP-Redirect-URI", REDIRECT_URI))
                .andExpect(header("TPP-Nok-Redirect-URI", REDIRECT_URI))
                .andExpect(jsonPath("$.access.accounts[0].iban").value("DE89370400440532013000"))
                .andExpect(jsonPath("$.access.accounts[1].iban").value("DE02120300000000202051"))
                .andExpect(jsonPath("$.access.balances[1].iban").value("DE02120300000000202051"))
                .andExpect(jsonPath("$.access.transactions").doesNotExist())
                .andExpect(jsonPath("$.recurringIndicator").value(true))
                .andExpect(jsonPath("$.validUntil").value("2027-01-31"))
                .andExpect(jsonPath("$.frequencyPerDay").value(4))
                .andExpect(jsonPath("$.combinedServiceIndicator").value(false))
                .andRespond(withSuccess(bgCreated(SCA), MediaType.APPLICATION_JSON));

        mockMvc.perform(bgForm("4")).andExpect(redirectedUrl(SCA));

        fixture.server.verify();
        assertThat(SessionData.getConsentId(session)).isEqualTo("bg-consent");
        assertThat(SessionData.getApiStandard(session)).isEqualTo("BerlinGroup");
        assertThat(SessionData.getBankId(session)).isEqualTo("bank-1");
    }

    @Test
    @DisplayName("Berlin Group: without an SCA link from OBP-API the PSU is told the consent cannot be confirmed")
    void berlinGroupConsentWithoutScaLink() throws Exception {
        String[] answers = {"{\"consentId\":\"bg-consent\"}", "{\"consentId\":\"bg-consent\",\"_links\":{}}",
                "{\"consentId\":\"bg-consent\",\"_links\":{\"scaRedirect\":{\"href\":\" \"}}}"};
        for (String answer : answers) {
            fixture.server.reset();
            fixture.expectClientToken();
            fixture.server.expect(requestTo(BG)).andRespond(withSuccess(answer, MediaType.APPLICATION_JSON));
            mockMvc.perform(bgForm("4"))
                    .andExpect(view().name("error"))
                    .andExpect(model().attribute("errorMsg", containsString("did not return a consent._links.scaRedirect")));
        }
        assertThat(SessionData.getConsentId(session)).isNull();
    }

    @Test
    @DisplayName("Berlin Group: a refused consent shows OBP's answer; an unreachable or failing OBP-API keeps the form")
    void berlinGroupConsentRefused() throws Exception {
        fixture.expectClientToken();
        fixture.server.expect(requestTo(BG)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"OBP-10034: bad iban\"}"));
        mockMvc.perform(bgForm("4"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", containsString("OBP-10034: bad iban")));

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(requestTo(BG)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        mockMvc.perform(bgForm("4"))
                .andExpect(view().name("index_bg"))
                .andExpect(model().attribute("errorMsg", containsString("502")));

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(requestTo(BG)).andRespond(withException(new IOException("Connection refused")));
        mockMvc.perform(bgForm("4"))
                .andExpect(view().name("index_bg"))
                .andExpect(model().attribute("errorMsg", containsString("Connection refused")));
    }

    @Test
    @DisplayName("Berlin Group: a refused client token, or a frequency that is not a number, ends on the error page")
    void berlinGroupConsentFailures() throws Exception {
        fixture.server.expect(requestTo(IDP + "/token")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        mockMvc.perform(bgForm("4"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "401 UNAUTHORIZED Unauthorized"));

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(never(), requestTo(BG));
        mockMvc.perform(bgForm("four"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "Internal Server Error"));
        fixture.server.verify();
    }

    @Test
    @DisplayName("Berlin Group: the list-consents utility goes to the provider with Hola's fixed consent id")
    void administrateConsents() throws Exception {
        fixture.expectClientToken();
        Map<String, String> query = query(redirect(post("/administrate_consents").session(session).param("bank", "bank-1")),
                IDP + "/auth");
        assertThat(query).containsEntry("consent_id", "Utility-List-Consents").containsEntry("api_standard", "BerlinGroup")
                .containsEntry("bank_id", "bank-1").containsEntry("scope", "openid+offline");
        assertSessionMatches(query);
        assertThat(SessionData.getApiStandard(session)).isEqualTo("BerlinGroup");

        fixture.server.reset();
        fixture.server.expect(requestTo(IDP + "/token")).andRespond(withStatus(HttpStatus.UNAUTHORIZED));
        mockMvc.perform(post("/administrate_consents").session(session).param("bank", "bank-1"))
                .andExpect(view().name("error")).andExpect(model().attribute("errorMsg", "401 UNAUTHORIZED Unauthorized"));

        fixture.server.reset();
        fixture.server.expect(requestTo(IDP + "/token")).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        ReflectionTestUtils.setField(fixture.provider, "openIDConfiguration", null);
        ReflectionTestUtils.setField(fixture.provider, "lastFailedFetch", System.currentTimeMillis());
        mockMvc.perform(post("/administrate_consents").session(session).param("bank", "bank-1"))
                .andExpect(view().name("error")).andExpect(model().attribute("errorMsg", "Internal Server Error"));
    }

    // ------------------------------------------------------------------------------------ OBP and VRP

    @Test
    @DisplayName("OBP: a consent request for everything is lodged, and an earlier consent cannot stand in for it")
    void obpConsentRequestForEverything() throws Exception {
        SessionData.setConsentId(session, "consent-of-an-earlier-flow");
        fixture.expectClientToken();
        fixture.server.expect(requestTo(OBP_REQUEST))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andExpect(jsonPath("$.everything").value(true))
                .andExpect(jsonPath("$.bank_id").value("bank-1"))
                .andExpect(jsonPath("$.time_to_live").value(3600))
                .andExpect(jsonPath("$.valid_from").value(utc("2026-12-02T10:00:00")))
                .andExpect(jsonPath("$.account_access", hasSize(0)))
                .andExpect(jsonPath("$.entitlements", hasSize(0)))
                .andRespond(withSuccess("{\"consent_request_id\":\"cr-1\"}", MediaType.APPLICATION_JSON));

        Map<String, String> query = query(redirect(obpForm("true", "OBP", "acc-1", "owner", "", "", "")), IDP + "/auth");

        fixture.server.verify();
        assertThat(query).containsEntry("consent_request_id", "cr-1").containsEntry("consent_id", "None")
                .containsEntry("api_standard", "OBP").containsEntry("everything_indicator", "true")
                .containsEntry("time_to_live_in_seconds", "3600").containsEntry("valid_from", utc("2026-12-02T10:00:00"))
                .containsEntry("scope", "openid+offline");
        assertSessionMatches(query);
        assertThat(SessionData.getConsentRequestId(session)).isEqualTo("cr-1");
        assertThat(SessionData.getConsentId(session)).isNull();
        assertThat(session.getAttribute("consent_request_id")).isEqualTo("cr-1");
        assertThat(SessionData.getBankId(session)).isEqualTo("bank-1");
    }

    @Test
    @DisplayName("OBP: without everything, each complete account row becomes an account access and an incomplete one is left out")
    void obpConsentRequestForAccounts() throws Exception {
        fixture.expectClientToken();
        fixture.server.expect(requestTo(OBP_REQUEST))
                .andExpect(jsonPath("$.everything").value(false))
                .andExpect(jsonPath("$.account_access", hasSize(1)))
                .andExpect(jsonPath("$.account_access[0].account_routing.scheme").value("OBP"))
                .andExpect(jsonPath("$.account_access[0].account_routing.address").value("acc-1"))
                .andExpect(jsonPath("$.account_access[0].view_id").value("owner"))
                .andRespond(withSuccess("{\"consent_request_id\":\"cr-1\"}", MediaType.APPLICATION_JSON));
        redirect(obpForm("false", "OBP", "acc-1", "owner", "OBP", "", "owner"));
        fixture.server.verify();

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(requestTo(OBP_REQUEST))
                .andExpect(jsonPath("$.account_access", hasSize(2)))
                .andExpect(jsonPath("$.account_access[1].account_routing.address").value("acc-2"))
                .andRespond(withSuccess("{\"consent_request_id\":\"cr-2\"}", MediaType.APPLICATION_JSON));
        redirect(obpForm("false", "OBP", "acc-1", "owner", "OBP", "acc-2", "auditor"));
        fixture.server.verify();
    }

    @Test
    @DisplayName("OBP: a refused or failed consent request, or an unreadable form, ends on the error page")
    void obpConsentRequestFailures() throws Exception {
        fixture.expectClientToken();
        fixture.server.expect(requestTo(OBP_REQUEST)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"OBP-10001: bad json\"}"));
        mockMvc.perform(obpForm("true", "", "", "", "", "", ""))
                .andExpect(view().name("error")).andExpect(model().attribute("errorMsg", containsString("OBP-10001: bad json")));

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(requestTo(OBP_REQUEST)).andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"OBP-50000\"}"));
        mockMvc.perform(obpForm("true", "", "", "", "", "", ""))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "500 INTERNAL_SERVER_ERROR Internal Server Error - {\"message\":\"OBP-50000\"}"));

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(never(), requestTo(OBP_REQUEST));
        Map<String, String> badTtl = obpFields("true", "", "", "", "", "", "");
        badTtl.put("time_to_live_in_seconds", "an hour");
        mockMvc.perform(form("/request_consents_obp", badTtl)).andExpect(view().name("error")).andExpect(model().attribute("errorMsg", "Internal Server Error"));

        fixture.server.reset();
        fixture.expectClientToken();
        Map<String, String> badDate = obpFields("true", "", "", "", "", "", "");
        badDate.put("valid_from", "tomorrow");
        mockMvc.perform(form("/request_consents_obp", badDate)).andExpect(view().name("error")).andExpect(model().attribute("errorMsg", "Internal Server Error"));
        fixture.server.verify();
    }

    @Test
    @DisplayName("VRP: the limits reach OBP-API as amounts with their own counts, and the PSU goes to the provider")
    void vrpConsentRequest() throws Exception {
        SessionData.setConsentId(session, "consent-of-an-earlier-flow");
        fixture.expectClientToken();
        fixture.server.expect(requestTo(VRP_REQUEST))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andExpect(jsonPath("$.from_account.bank_routing.address").value("bank-1"))
                .andExpect(jsonPath("$.from_account.account_routing.address").value("acc-1"))
                .andExpect(jsonPath("$.to_account.account_routing.address").value("acc-2"))
                .andExpect(jsonPath("$.to_account.branch_routing.scheme").value("BRANCH"))
                .andExpect(jsonPath("$.to_account.limit.currency").value("EUR"))
                .andExpect(jsonPath("$.to_account.limit.max_single_amount").value("10"))
                .andExpect(jsonPath("$.to_account.limit.max_monthly_amount").value("100"))
                .andExpect(jsonPath("$.to_account.limit.max_number_of_monthly_transactions").value(3))
                .andExpect(jsonPath("$.to_account.limit.max_yearly_amount").value("1000"))
                .andExpect(jsonPath("$.to_account.limit.max_number_of_yearly_transactions").value(30))
                .andExpect(jsonPath("$.to_account.limit.max_total_amount").value("5000"))
                .andExpect(jsonPath("$.to_account.limit.max_number_of_transactions").value(300))
                .andExpect(jsonPath("$.time_to_live").value(3600))
                .andExpect(jsonPath("$.email").value("psu@example.com"))
                .andExpect(jsonPath("$.phone_number").value("+490000000000"))
                .andRespond(withSuccess("{\"consent_request_id\":\"cr-vrp\"}", MediaType.APPLICATION_JSON));

        Map<String, String> query = query(redirect(vrpForm("3")), IDP + "/auth");

        fixture.server.verify();
        assertThat(query).containsEntry("consent_request_id", "cr-vrp").containsEntry("api_standard", "OBP")
                .containsEntry("consent_id", "None");
        assertSessionMatches(query);
        assertThat(SessionData.getConsentRequestId(session)).isEqualTo("cr-vrp");
        assertThat(SessionData.getConsentId(session)).isNull();
    }

    @Test
    @DisplayName("VRP: a refused or failed request, or a count that is not a number, ends on the error page")
    void vrpConsentRequestFailures() throws Exception {
        fixture.expectClientToken();
        fixture.server.expect(requestTo(VRP_REQUEST)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"message\":\"OBP-30001: no such account\"}"));
        mockMvc.perform(vrpForm("3"))
                .andExpect(view().name("error")).andExpect(model().attribute("errorMsg", containsString("OBP-30001")));

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(requestTo(VRP_REQUEST)).andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));
        mockMvc.perform(vrpForm("3"))
                .andExpect(view().name("error")).andExpect(model().attribute("errorMsg", "503 SERVICE_UNAVAILABLE Service Unavailable"));

        fixture.server.reset();
        fixture.expectClientToken();
        fixture.server.expect(never(), requestTo(VRP_REQUEST));
        mockMvc.perform(vrpForm("three"))
                .andExpect(view().name("error")).andExpect(model().attribute("errorMsg", "Internal Server Error"));
        fixture.server.verify();
    }

    // ------------------------------------------------------------------------------------------ helpers

    private String redirect(MockHttpServletRequestBuilder request) throws Exception {
        String viewName = mockMvc.perform(request).andReturn().getModelAndView().getViewName();
        assertThat(viewName).startsWith("redirect:");
        return viewName.substring("redirect:".length());
    }

    /** The query of an authorization redirect, values as sent (still URL-encoded). */
    private static Map<String, String> query(String location, String endpoint) {
        assertThat(location).startsWith(endpoint + "?");
        Map<String, String> query = new LinkedHashMap<>();
        for (String pair : location.substring(endpoint.length() + 1).split("&")) {
            String[] parts = pair.split("=", 2);
            query.put(parts[0], parts.length == 2 ? parts[1] : "");
        }
        return query;
    }

    /** state, nonce and the PKCE challenge sent to the provider are the ones the callback will check. */
    private void assertSessionMatches(Map<String, String> query) {
        assertThat(query.get("state")).isNotBlank().isEqualTo(SessionData.getState(session));
        assertThat(query.get("nonce")).isNotBlank().isEqualTo(SessionData.getNonce(session));
        assertThat(query.get("code_challenge")).isEqualTo(PKCEUtil.generateCodeChallenge(SessionData.getCodeVerifier(session)));
        assertThat(query.get("state")).isNotEqualTo(query.get("nonce"));
    }

    private MockHttpServletRequestBuilder form(String path, Map<String, String> fields) {
        MockHttpServletRequestBuilder request = post(path).session(session);
        fields.forEach(request::param);
        return request;
    }

    private MockHttpServletRequestBuilder ukForm(String path) {
        return post(path).session(session).param("bank", "bank-1")
                .param("consents", "ReadAccountsBasic", "ReadBalances")
                .param("transaction_from_time", "2026-01-01 08:00:00")
                .param("transaction_to_time", "2026-12-31T23:59:59")
                .param("expiration_time", "2027-01-31T10:20:30");
    }

    private MockHttpServletRequestBuilder bgForm(String frequencyPerDay) {
        return post("/request_consents_bg").session(session).param("bank", "bank-1")
                .param("iban", " DE89 3704 0044 0532 0130 00 ,DE02120300000000202051")
                .param("consents", "ReadAccountsBerlinGroup", "ReadBalancesBerlinGroup")
                .param("recurring_indicator", "TRUE").param("frequency_per_day", frequencyPerDay)
                .param("expiration_time", "2027-01-31T10:20:30");
    }

    private static Map<String, String> obpFields(String everything, String scheme, String address, String view,
                                                 String scheme2, String address2, String view2) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put("bank", "bank-1");
        fields.put("time_to_live_in_seconds", "3600");
        fields.put("valid_from", "2026-12-02T10:00:00");
        fields.put("everything_indicator", everything);
        fields.put("permission_routing_scheme", scheme);
        fields.put("permission_routing_address", address);
        fields.put("permission_view_id", view);
        fields.put("permission_routing_scheme_2", scheme2);
        fields.put("permission_routing_address_2", address2);
        fields.put("permission_view_id_2", view2);
        return fields;
    }

    private MockHttpServletRequestBuilder obpForm(String everything, String scheme, String address, String view,
                                                  String scheme2, String address2, String view2) {
        return form("/request_consents_obp", obpFields(everything, scheme, address, view, scheme2, address2, view2));
    }

    private MockHttpServletRequestBuilder vrpForm(String monthlyCount) {
        return post("/request_consents_obp_vrp").session(session)
                .param("bank", "bank-1").param("time_to_live_in_seconds", "3600").param("valid_from", "2026-12-02T10:00:00")
                .param("email", "psu@example.com").param("phone_number", "+490000000000")
                .param("from_bank_routing_scheme", "OBP").param("from_bank_routing_address", "bank-1")
                .param("from_routing_scheme", "OBP").param("from_routing_address", "acc-1")
                .param("to_bank_routing_scheme", "OBP").param("to_bank_routing_address", "bank-1")
                .param("to_branch_routing_scheme", "BRANCH").param("to_branch_routing_address", "branch-1")
                .param("to_routing_scheme", "OBP").param("to_routing_address", "acc-2")
                .param("counterparty_name", "Payee").param("currency", "EUR")
                .param("max_single_amount", "10").param("max_monthly_amount", "100")
                .param("max_yearly_amount", "1000").param("max_number_of_monthly_transactions", monthlyCount)
                .param("max_number_of_yearly_transactions", "30").param("max_total_amount", "5000")
                .param("max_number_of_transactions", "300");
    }

    private static String bgCreated(String scaHref) {
        return "{\"consentId\":\"bg-consent\",\"consentStatus\":\"received\",\"_links\":{\"scaRedirect\":{\"href\":\"" + scaHref + "\"}}}";
    }

    /** The form's local time as UTC, the way localToGMT converts it on this machine's time zone. */
    private static String utc(String local) {
        return LocalDateTime.parse(local).atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC)
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'"));
    }
}
