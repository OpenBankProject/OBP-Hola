package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What the page script gets back from the data calls when something upstream says no.
 *
 * - UK and Berlin Group reads pass OBP-API's error through with OBP's own status and body.
 * - OBP-native reads answer 200 with OBP's error JSON as the body: the page script checks the code in
 *   that body (data.code > 399) and shows its message, so this is how those pages expect errors.
 * - When Hola cannot get its own client-credentials token, every call answers 502 with the reason and
 *   nothing reaches OBP-API: the failure is the identity provider's, not the call the PSU asked for.
 */
class DataCallErrorsTest {

    private static final String OBP = "http://obp.test";
    private static final String V31 = OBP + "/open-banking/v3.1";
    private static final String V401 = OBP + "/open-banking/v4.0.1/aisp";
    private static final String BG = OBP + "/berlin-group/v1.3";
    private static final String V510 = OBP + "/obp/v5.1.0";
    private static final String CONSUMER_KEY = "hola-client";
    private static final String CLIENT_TOKEN = "hola-client-token";

    private static final String OBP_ERROR = "{\"code\":403,\"message\":\"OBP-35003: Consent not found\"}";

    private MockMvc mockMvc;
    private MockRestServiceServer obp;
    private MockHttpSession session;
    private IndexController tokens;

    @BeforeEach
    void setUp() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        obp = MockRestServiceServer.bindTo(restTemplate).build();

        OtherController controller = new OtherController();
        ReflectionTestUtils.setField(controller, "restTemplate", restTemplate);
        IdentityProviderConfig identityProvider = new IdentityProviderConfig();
        ReflectionTestUtils.setField(identityProvider, "clientId", CONSUMER_KEY);
        ReflectionTestUtils.setField(controller, "identityProviders",
                new IdentityProviders(Collections.singletonList(identityProvider)));
        tokens = mock(IndexController.class);
        when(tokens.getClientCredentialsToken()).thenReturn(CLIENT_TOKEN);
        ReflectionTestUtils.setField(controller, "indexController", tokens);

        set(controller, "getAccountsUrl", V31 + "/accounts");
        set(controller, "getAccountUrl", V31 + "/accounts/ACCOUNT_ID");
        set(controller, "getBalanceUrl", V31 + "/accounts/ACCOUNT_ID/balances");
        set(controller, "getTransactionsUrl", V31 + "/accounts/ACCOUNT_ID/transactions");
        set(controller, "getAccountsUrlV401", V401 + "/accounts");
        set(controller, "getAccountUrlV401", V401 + "/accounts/ACCOUNT_ID");
        set(controller, "getBalanceUrlV401", V401 + "/accounts/ACCOUNT_ID/balances");
        set(controller, "getTransactionsUrlV401", V401 + "/accounts/ACCOUNT_ID/transactions");
        set(controller, "getBerlinGroupAccountsUrl", BG + "/accounts");
        set(controller, "getBerlinGroupAccountUrl", BG + "/accounts/ACCOUNT_ID");
        set(controller, "getBerlinGroupBalanceUrl", BG + "/accounts/ACCOUNT_ID/balances");
        set(controller, "getBerlinGroupTransactionsUrl", BG + "/accounts/ACCOUNT_ID/transactions?bookingStatus=both");
        set(controller, "initiatePaymentBerlinGroupUrl", BG + "/payments/sepa-credit-transfers");
        set(controller, "getObpAccountsUrl", V510 + "/banks/BANK_ID/accounts/private");
        set(controller, "getCoreAccountByIdThroughView", V510 + "/banks/BANK_ID/accounts/ACCOUNT_ID/views/VIEW_ID");
        set(controller, "getBankAccountBalancesThroughView", V510 + "/banks/BANK_ID/accounts/ACCOUNT_ID/views/VIEW_ID/balances");
        set(controller, "getTransactionsForBankAccount", V510 + "/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/transactions");
        set(controller, "getExplicitCounterpartiesForAccount", V510 + "/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/counterparties");
        set(controller, "selfRevokeConsentUrl", V510 + "/my/consent/current");
        set(controller, "mtlsClientCertificateInfo", V510 + "/my/mtls/certificate/current");
        set(controller, "getConsentByConsentId", V510 + "/consumer/current/consents/CONSENT_ID");

        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        session = new MockHttpSession();
        SessionData.setConsentId(session, "consent-1");
        SessionData.setBankId(session, "bank-1");
        SessionData.setApiStandard(session, "BerlinGroup");
    }

    private static final String[][] UK_READS = {
            {"/account", V31 + "/accounts"},
            {"/account/acc-1", V31 + "/accounts/acc-1"},
            {"/balances/account_id/acc-1", V31 + "/accounts/acc-1/balances"},
            {"/transactions/account_id/acc-1", V31 + "/accounts/acc-1/transactions"},
            {"/account_uk4", V401 + "/accounts"},
            {"/account_uk4/acc-1", V401 + "/accounts/acc-1"},
            {"/balances_uk4/account_id/acc-1", V401 + "/accounts/acc-1/balances"},
            {"/transactions_uk4/account_id/acc-1", V401 + "/accounts/acc-1/transactions"},
    };

    private static final String[][] BG_READS = {
            {"/account_bg", BG + "/accounts"},
            {"/account_bg/acc-1", BG + "/accounts/acc-1"},
            {"/balances_bg/account_id/acc-1", BG + "/accounts/acc-1/balances"},
            {"/transactions_bg/account_id/acc-1", BG + "/accounts/acc-1/transactions?bookingStatus=both"},
    };

    private static final String[][] OBP_READS = {
            {"/account_obp", V510 + "/banks/bank-1/accounts/private"},
            {"/account_obp/bank-1/acc-1/owner", V510 + "/banks/bank-1/accounts/acc-1/views/owner"},
            {"/balances_obp/bank_id/bank-1/account_id/acc-1/view_id/owner", V510 + "/banks/bank-1/accounts/acc-1/views/owner/balances"},
            {"/transactions_obp/bank_id/bank-1/account_id/acc-1/view_id/owner", V510 + "/banks/bank-1/accounts/acc-1/owner/transactions"},
            {"/counterparties_obp/bank_id/bank-1/account_id/acc-1/view_id/owner", V510 + "/banks/bank-1/accounts/acc-1/owner/counterparties"},
            {"/mtls_client_cert_info", V510 + "/my/mtls/certificate/current"},
            {"/consent_info", V510 + "/consumer/current/consents/consent-1"},
    };

    @Test
    @DisplayName("UK and Berlin Group reads answer with OBP-API's own error status and body, client or server side")
    void ukAndBerlinGroupErrorsPassThrough() throws Exception {
        for (String[][] reads : new String[][][]{UK_READS, BG_READS}) {
            for (String[] read : reads) {
                for (HttpStatus upstream : new HttpStatus[]{HttpStatus.FORBIDDEN, HttpStatus.INTERNAL_SERVER_ERROR}) {
                    obp.reset();
                    obp.expect(requestTo(read[1])).andExpect(method(HttpMethod.GET))
                            .andRespond(withStatus(upstream).contentType(MediaType.APPLICATION_JSON).body(OBP_ERROR));
                    mockMvc.perform(get(read[0]).session(session))
                            .andExpect(status().is(upstream.value()))
                            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                            .andExpect(content().json(OBP_ERROR));
                    obp.verify();
                }
            }
        }
    }

    @Test
    @DisplayName("OBP-native reads answer 200 with OBP-API's error JSON, which the page script reads the code from")
    void obpNativeErrorsComeBackAsTheBody() throws Exception {
        for (String[] read : OBP_READS) {
            obp.reset();
            obp.expect(requestTo(read[1]))
                    .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON).body(OBP_ERROR));
            mockMvc.perform(get(read[0]).session(session))
                    .andExpect(status().isOk())
                    .andExpect(content().json(OBP_ERROR));
            obp.verify();
        }
        obp.reset();
        obp.expect(requestTo(V510 + "/my/consent/current")).andExpect(method(HttpMethod.DELETE))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body(OBP_ERROR));
        mockMvc.perform(get("/revoke_consent_obp").session(session))
                .andExpect(status().isOk()).andExpect(content().json(OBP_ERROR));
    }

    @Test
    @DisplayName("OBP-native reads carry the consent, the consumer and Hola's token to mTLS and consent info as well")
    void mtlsAndConsentInfoHeaders() throws Exception {
        for (String[] read : new String[][]{OBP_READS[5], OBP_READS[6]}) {
            obp.reset();
            obp.expect(requestTo(read[1]))
                    .andExpect(header("Consent-Id", "consent-1"))
                    .andExpect(header("Consumer-Key", CONSUMER_KEY))
                    .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                    .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));
            mockMvc.perform(get(read[0]).session(session)).andExpect(jsonPath("$.ok").value(true));
            obp.verify();
        }
    }

    @Test
    @DisplayName("without Hola's client token every data call is a 502 with the reason, and OBP-API is not called")
    void noClientTokenIsABadGateway() throws Exception {
        when(tokens.getClientCredentialsToken()).thenThrow(
                new HttpClientErrorException(HttpStatus.UNAUTHORIZED, "Unauthorized"));
        obp.expect(never(), anything());
        for (String[][] reads : new String[][][]{UK_READS, BG_READS, OBP_READS}) {
            for (String[] read : reads) {
                mockMvc.perform(get(read[0]).session(session))
                        .andExpect(status().isBadGateway())
                        .andExpect(jsonPath("$.code").value(502))
                        .andExpect(jsonPath("$.message", containsString("could not obtain its client-credentials token")))
                        .andExpect(jsonPath("$.message", containsString("401")));
            }
        }
        for (String other : new String[]{"/revoke_consent_obp",
                "/payment_obp/bank-1/acc-1/owner/cp-1/EUR/1.00/rent/SHARED/2026-12-31",
                "/payment_obp_sepa/bank-1/acc-1/owner/DE72370400440532013112/EUR/1.00/rent/SHARED/2026-12-31",
                "/payment_obp_account/bank-1/acc-1/owner/bank-2/acc-2/EUR/1.00/rent/SHARED/2026-12-31"}) {
            mockMvc.perform(get(other).session(session)).andExpect(status().isBadGateway());
        }
        mockMvc.perform(post("/initiate_payment_bg/DE02120300000000202051/Payee/DE89370400440532013000/1.00/EUR")
                        .session(session))
                .andExpect(status().isBadGateway());
        obp.verify();
    }

    @Test
    @DisplayName("a parse or signing failure while minting the token is a 502 as well")
    void checkedTokenFailureIsABadGateway() throws Exception {
        when(tokens.getClientCredentialsToken()).thenThrow(new java.text.ParseException("bad key", 0));
        mockMvc.perform(get("/account_uk4").session(session))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message", containsString("bad key")));
    }

    @Test
    @DisplayName("the PSU's address is the first forwarded entry, else the peer, else nothing")
    void psuIpAddress() {
        MockHttpServletRequest forwarded = new MockHttpServletRequest();
        forwarded.addHeader("X-Forwarded-For", " 198.51.100.4 , 10.0.0.1");
        assertThat(OtherController.psuIpAddress(forwarded)).isEqualTo("198.51.100.4");

        MockHttpServletRequest blankForwarded = new MockHttpServletRequest();
        blankForwarded.addHeader("X-Forwarded-For", "  ");
        blankForwarded.setRemoteAddr("203.0.113.9");
        assertThat(OtherController.psuIpAddress(blankForwarded)).isEqualTo("203.0.113.9");

        MockHttpServletRequest noAddress = new MockHttpServletRequest();
        noAddress.setRemoteAddr("");
        assertThat(OtherController.psuIpAddress(noAddress)).isNull();
        noAddress.setRemoteAddr(null);
        assertThat(OtherController.psuIpAddress(noAddress)).isNull();
    }

    private static void set(Object target, String field, String value) {
        ReflectionTestUtils.setField(target, field, value);
    }
}
