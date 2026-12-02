package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.VO.SessionData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * What the UK Open Banking v3.1 and v4.0.1 reads, and the OBP-native reads, put on the wire: the consent, the consumer, and
 * Hola's own client-credentials token, never a token of the PSU's.
 *
 * Driven standalone, like BerlinGroupConsentCallsTest, with the outbound RestTemplate intercepted
 * by MockRestServiceServer so nothing leaves the JVM.
 */
class UkConsentCallsTest {

    private static final String V31 = "http://obp.test/open-banking/v3.1";
    private static final String V401 = "http://obp.test/open-banking/v4.0.1/aisp";
    private static final String OBP = "http://obp.test/obp/v5.1.0";
    private static final String BANK_ID = "bank-under-test";
    private static final String VIEW_ID = "view-under-test";
    private static final String CONSUMER_KEY = "test-consumer-key";
    private static final String CONSENT_ID = "consent-under-test";
    private static final String ACCOUNT_ID = "account-under-test";
    private static final String CLIENT_TOKEN = "hola-client-credentials-token";

    private MockMvc mockMvc;
    private MockRestServiceServer obp;
    private MockHttpSession session;

    @BeforeEach
    void setUp() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        obp = MockRestServiceServer.bindTo(restTemplate).build();

        OtherController controller = new OtherController();
        ReflectionTestUtils.setField(controller, "restTemplate", restTemplate);
        com.openbankproject.identityprovider.auth.IdentityProviderConfig identityProvider =
                new com.openbankproject.identityprovider.auth.IdentityProviderConfig();
        ReflectionTestUtils.setField(identityProvider, "clientId", CONSUMER_KEY);
        ReflectionTestUtils.setField(controller, "identityProviders", new com.openbankproject.identityprovider.auth.IdentityProviders(
                java.util.Collections.singletonList(identityProvider)));
        IndexController tokens = mock(IndexController.class);
        when(tokens.getClientCredentialsToken()).thenReturn(CLIENT_TOKEN);
        ReflectionTestUtils.setField(controller, "indexController", tokens);
        ReflectionTestUtils.setField(controller, "getAccountsUrl", V31 + "/accounts");
        ReflectionTestUtils.setField(controller, "getAccountUrl", V31 + "/accounts/ACCOUNT_ID");
        ReflectionTestUtils.setField(controller, "getBalanceUrl", V31 + "/accounts/ACCOUNT_ID/balances");
        ReflectionTestUtils.setField(controller, "getTransactionsUrl", V31 + "/accounts/ACCOUNT_ID/transactions");
        ReflectionTestUtils.setField(controller, "getAccountsUrlV401", V401 + "/accounts");
        ReflectionTestUtils.setField(controller, "getAccountUrlV401", V401 + "/accounts/ACCOUNT_ID");
        ReflectionTestUtils.setField(controller, "getBalanceUrlV401", V401 + "/accounts/ACCOUNT_ID/balances");
        ReflectionTestUtils.setField(controller, "getTransactionsUrlV401", V401 + "/accounts/ACCOUNT_ID/transactions");
        ReflectionTestUtils.setField(controller, "getObpAccountsUrl", OBP + "/banks/BANK_ID/accounts/private");
        ReflectionTestUtils.setField(controller, "getCoreAccountByIdThroughView", OBP + "/banks/BANK_ID/accounts/ACCOUNT_ID/views/VIEW_ID");
        ReflectionTestUtils.setField(controller, "getBankAccountBalancesThroughView", OBP + "/banks/BANK_ID/accounts/ACCOUNT_ID/views/VIEW_ID/balances");
        ReflectionTestUtils.setField(controller, "getTransactionsForBankAccount", OBP + "/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/transactions");
        ReflectionTestUtils.setField(controller, "getExplicitCounterpartiesForAccount", OBP + "/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/counterparties");
        ReflectionTestUtils.setField(controller, "selfRevokeConsentUrl", OBP + "/my/consent/current");

        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        session = new MockHttpSession();
        SessionData.setConsentId(session, CONSENT_ID);
        SessionData.setBankId(session, BANK_ID);
    }

    @Test
    @DisplayName("every UK read carries the consent, the consumer, and Hola's own client token")
    void readsCarryConsentConsumerAndClientToken() throws Exception {
        // A client id is not a secret, and an OBP Consumer created on first sight of a token keeps a
        // generated key, so Consumer-Key alone cannot say which application is asking. The token can.
        String[][] calls = {
                {"/account", V31 + "/accounts"},
                {"/account/" + ACCOUNT_ID, V31 + "/accounts/" + ACCOUNT_ID},
                {"/balances/account_id/" + ACCOUNT_ID, V31 + "/accounts/" + ACCOUNT_ID + "/balances"},
                {"/transactions/account_id/" + ACCOUNT_ID, V31 + "/accounts/" + ACCOUNT_ID + "/transactions"},
                {"/account_uk4", V401 + "/accounts"},
                {"/account_uk4/" + ACCOUNT_ID, V401 + "/accounts/" + ACCOUNT_ID},
                {"/balances_uk4/account_id/" + ACCOUNT_ID, V401 + "/accounts/" + ACCOUNT_ID + "/balances"},
                {"/transactions_uk4/account_id/" + ACCOUNT_ID, V401 + "/accounts/" + ACCOUNT_ID + "/transactions"},
        };

        for (String[] call : calls) {
            obp.reset();
            obp.expect(requestTo(call[1]))
                    .andExpect(method(HttpMethod.GET))
                    .andExpect(header("Consent-Id", CONSENT_ID))
                    .andExpect(header("Consumer-Key", CONSUMER_KEY))
                    .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                    .andRespond(withSuccess("{\"Data\":{\"Account\":[]}}", MediaType.APPLICATION_JSON));

            mockMvc.perform(get(call[0]).session(session)).andExpect(status().isOk());
            obp.verify();
        }
    }

    @Test
    @DisplayName("every OBP-native consent call carries the same three headers")
    void obpNativeCallsCarryConsentConsumerAndClientToken() throws Exception {
        String view = "/" + ACCOUNT_ID + "/" + VIEW_ID;
        String[][] calls = {
                {"GET", "/account_obp", OBP + "/banks/" + BANK_ID + "/accounts/private"},
                {"GET", "/account_obp/" + BANK_ID + view,
                        OBP + "/banks/" + BANK_ID + "/accounts/" + ACCOUNT_ID + "/views/" + VIEW_ID},
                {"GET", "/balances_obp/bank_id/" + BANK_ID + "/account_id/" + ACCOUNT_ID + "/view_id/" + VIEW_ID,
                        OBP + "/banks/" + BANK_ID + "/accounts/" + ACCOUNT_ID + "/views/" + VIEW_ID + "/balances"},
                {"GET", "/transactions_obp/bank_id/" + BANK_ID + "/account_id/" + ACCOUNT_ID + "/view_id/" + VIEW_ID,
                        OBP + "/banks/" + BANK_ID + "/accounts/" + ACCOUNT_ID + "/" + VIEW_ID + "/transactions"},
                {"GET", "/counterparties_obp/bank_id/" + BANK_ID + "/account_id/" + ACCOUNT_ID + "/view_id/" + VIEW_ID,
                        OBP + "/banks/" + BANK_ID + "/accounts/" + ACCOUNT_ID + "/" + VIEW_ID + "/counterparties"},
                {"DELETE", "/revoke_consent_obp", OBP + "/my/consent/current"},
        };

        for (String[] call : calls) {
            obp.reset();
            obp.expect(requestTo(call[2]))
                    .andExpect(method(HttpMethod.valueOf(call[0])))
                    .andExpect(header("Consent-Id", CONSENT_ID))
                    .andExpect(header("Consumer-Key", CONSUMER_KEY))
                    .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                    .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

            mockMvc.perform(get(call[1]).session(session)).andExpect(status().isOk());
            obp.verify();
        }
    }
}
