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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.never;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.anything;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.headerDoesNotExist;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The Berlin Group payment as a TPP makes it in the Redirect SCA approach. Hola initiates the payment
 * with its own client token, never with the PSU's token and never with the account-information
 * consent, and tells OBP-API where the PSU comes back to. The PSU authorises it at the bank (OBP-API's
 * scaRedirect, the Portal page), and on the way back Hola reads the payment status with its client
 * token and shows it.
 */
class BerlinGroupPaymentRedirectTest {

    private static final String BASE = "http://obp.test";
    private static final String PAYMENTS = BASE + "/berlin-group/v1.3/payments/sepa-credit-transfers";
    private static final String CONSUMER_KEY = "test-consumer-key";
    private static final String CLIENT_TOKEN = "hola-client-credentials-token";
    private static final String HOLA_MAIN = "https://hola.test/main.html";
    private static final String RETURN_URI = "https://hola.test/bg-payment-return";
    private static final String NOK_URI = "https://hola.test/bg-payment-return?result=nok";
    private static final String SCA_REDIRECT = "https://portal.test/confirm-bg-payment?paymentId=pay-1";
    private static final String LODGED = "{\"transactionStatus\":\"RCVD\",\"paymentId\":\"pay-1\","
            + "\"_links\":{\"scaRedirect\":{\"href\":\"" + SCA_REDIRECT + "\"},"
            + "\"status\":{\"href\":\"/v1.3/payments/sepa-credit-transfers/pay-1/status\"}}}";

    private MockMvc mockMvc;
    private MockRestServiceServer obp;
    private MockHttpSession session;
    private IdentityProviderConfig identityProvider;
    private IndexController tokens;

    @BeforeEach
    void setUp() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        obp = MockRestServiceServer.bindTo(restTemplate).build();
        OtherController controller = new OtherController();
        ReflectionTestUtils.setField(controller, "restTemplate", restTemplate);
        identityProvider = new IdentityProviderConfig();
        ReflectionTestUtils.setField(identityProvider, "clientId", CONSUMER_KEY);
        ReflectionTestUtils.setField(identityProvider, "redirectUri", HOLA_MAIN);
        ReflectionTestUtils.setField(controller, "identityProviders",
                new IdentityProviders(Collections.singletonList(identityProvider)));
        tokens = mock(IndexController.class);
        when(tokens.getClientCredentialsToken()).thenReturn(CLIENT_TOKEN);
        ReflectionTestUtils.setField(controller, "indexController", tokens);
        ReflectionTestUtils.setField(controller, "initiatePaymentBerlinGroupUrl", PAYMENTS);
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        session = new MockHttpSession();
        SessionData.setApiStandard(session, "BerlinGroup");
        SessionData.setConsentId(session, "ais-consent");
    }

    @Test
    @DisplayName("the payment is initiated with Hola's client token and its return addresses, not with the consent")
    void initiationCarriesTheTppIdentityAndReturnAddresses() throws Exception {
        obp.expect(requestTo(PAYMENTS))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andExpect(header("Consumer-Key", CONSUMER_KEY))
                .andExpect(header("TPP-Redirect-URI", RETURN_URI))
                .andExpect(header("TPP-Nok-Redirect-URI", NOK_URI))
                .andExpect(headerDoesNotExist("Consent-ID"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(LODGED));

        mockMvc.perform(post("/initiate_payment_bg/DE02/Creditor/DE01/1/EUR").session(session))
                .andExpect(status().isOk())
                .andExpect(content().json(LODGED));
        obp.verify();
        assertThat(session.getAttribute(OtherController.BG_PAYMENT_ID)).isEqualTo("pay-1");
    }

    @Test
    @DisplayName("without a configured redirect URI the return address is built from Hola's own address")
    void returnAddressFromTheRequestWhenNoRedirectUriIsConfigured() throws Exception {
        ReflectionTestUtils.setField(identityProvider, "redirectUri", null);
        obp.expect(requestTo(PAYMENTS))
                .andExpect(header("TPP-Redirect-URI", "https://hola.example:8443/bg-payment-return"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON).body(LODGED));

        mockMvc.perform(post("/initiate_payment_bg/DE02/Creditor/DE01/1/EUR").session(session)
                .with(request -> {
                    request.setScheme("https");
                    request.setServerName("hola.example");
                    request.setServerPort(8443);
                    return request;
                })).andExpect(status().isOk());
        obp.verify();
    }

    @Test
    @DisplayName("a refused initiation leaves no payment behind to wait for")
    void refusedInitiationRemembersNothing() throws Exception {
        obp.expect(requestTo(PAYMENTS)).andRespond(withStatus(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON).body("{\"tppMessages\":[{\"text\":\"OBP-40003\"}]}"));
        session.setAttribute(OtherController.BG_PAYMENT_ID, "an-older-one");

        mockMvc.perform(post("/initiate_payment_bg/DE02/Creditor/DE01/1/EUR").session(session))
                .andExpect(status().isBadRequest());
        assertThat(session.getAttribute(OtherController.BG_PAYMENT_ID)).isNull();
    }

    @Test
    @DisplayName("back from the bank, Hola reads the payment status with its client token and shows it")
    void returnReadsTheStatus() throws Exception {
        session.setAttribute(OtherController.BG_PAYMENT_ID, "pay-1");
        obp.expect(requestTo(PAYMENTS + "/pay-1/status"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andExpect(header("Consumer-Key", CONSUMER_KEY))
                .andExpect(headerDoesNotExist("Consent-ID"))
                .andRespond(withSuccess("{\"transactionStatus\":\"ACCP\"}", MediaType.APPLICATION_JSON));

        mockMvc.perform(get("/bg-payment-return").session(session))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/main"));
        obp.verify();
        assertThat(session.getAttribute(OtherController.BG_PAYMENT_STATUS)).isEqualTo("ACCP");
        assertThat(session.getAttribute(OtherController.BG_PAYMENT_OUTCOME)).isEqualTo("authorised");
    }

    @Test
    @DisplayName("a PSU who declined comes back to the Nok address, and the status is still read")
    void declinedPayment() throws Exception {
        session.setAttribute(OtherController.BG_PAYMENT_ID, "pay-1");
        obp.expect(requestTo(PAYMENTS + "/pay-1/status"))
                .andRespond(withSuccess("{\"transactionStatus\":\"RCVD\"}", MediaType.APPLICATION_JSON));

        mockMvc.perform(get("/bg-payment-return").param("result", "nok").session(session))
                .andExpect(redirectedUrl("/main"));
        assertThat(session.getAttribute(OtherController.BG_PAYMENT_STATUS)).isEqualTo("RCVD");
        assertThat(session.getAttribute(OtherController.BG_PAYMENT_OUTCOME)).isEqualTo("declined");
    }

    @Test
    @DisplayName("a status read that OBP-API refuses is shown as that refusal")
    void refusedStatusRead() throws Exception {
        session.setAttribute(OtherController.BG_PAYMENT_ID, "pay-1");
        obp.expect(requestTo(PAYMENTS + "/pay-1/status")).andRespond(withStatus(HttpStatus.FORBIDDEN)
                .contentType(MediaType.APPLICATION_JSON).body("{\"tppMessages\":[{\"text\":\"OBP-40062: not yours\"}]}"));

        mockMvc.perform(get("/bg-payment-return").session(session)).andExpect(redirectedUrl("/main"));
        assertThat(session.getAttribute(OtherController.BG_PAYMENT_STATUS)).isNull();
        assertThat((String) session.getAttribute(OtherController.BG_PAYMENT_ERROR)).contains("OBP-40062");
    }

    @Test
    @DisplayName("arriving with no payment in progress calls nothing")
    void returnWithoutAPayment() throws Exception {
        obp.expect(never(), anything());
        mockMvc.perform(get("/bg-payment-return").session(session)).andExpect(redirectedUrl("/main"));
        obp.verify();
        assertThat(session.getAttribute(OtherController.BG_PAYMENT_ERROR)).isNotNull();
    }

    @Test
    @DisplayName("when the identity provider will not issue Hola's token, a JSON call answers 502 with the reason")
    void tokenFailureOnAJsonCallIsABadGateway() throws Exception {
        when(tokens.getClientCredentialsToken()).thenThrow(
                new HttpClientErrorException(HttpStatus.UNAUTHORIZED, "invalid_client"));
        obp.expect(never(), anything());

        mockMvc.perform(get("/account_bg").session(session))
                .andExpect(status().isBadGateway())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("client-credentials token")));
        mockMvc.perform(post("/initiate_payment_bg/DE02/Creditor/DE01/1/EUR").session(session))
                .andExpect(status().isBadGateway());
        obp.verify();
    }

    @Test
    @DisplayName("back from the bank while the identity provider is down, the PSU still lands on the main page with the reason")
    void tokenFailureOnReturnStillGoesBackToMain() throws Exception {
        when(tokens.getClientCredentialsToken()).thenThrow(new IllegalStateException("The identity provider cannot be reached"));
        session.setAttribute(OtherController.BG_PAYMENT_ID, "pay-1");
        obp.expect(never(), anything());

        mockMvc.perform(get("/bg-payment-return").session(session))
                .andExpect(status().isFound())
                .andExpect(redirectedUrl("/main"));
        assertThat((String) session.getAttribute(OtherController.BG_PAYMENT_ERROR)).contains("cannot be reached");
    }

    @Test
    @DisplayName("a payment is not initiated by a GET, so a link or image on another site cannot start one")
    void getDoesNotInitiate() throws Exception {
        obp.expect(never(), anything());
        mockMvc.perform(get("/initiate_payment_bg/DE02/Creditor/DE01/1/EUR").session(session))
                .andExpect(status().isMethodNotAllowed());
        obp.verify();
    }

    @Test
    @DisplayName("a session that has not been through a Berlin Group consent cannot initiate a payment")
    void paymentNeedsABerlinGroupConsentInTheSession() throws Exception {
        obp.expect(never(), anything());

        mockMvc.perform(post("/initiate_payment_bg/DE02/Creditor/DE01/1/EUR").session(new MockHttpSession()))
                .andExpect(status().isForbidden());
        MockHttpSession ukSession = new MockHttpSession();
        SessionData.setApiStandard(ukSession, "UKOpenBankingV401");
        SessionData.setConsentId(ukSession, "uk-consent");
        mockMvc.perform(post("/initiate_payment_bg/DE02/Creditor/DE01/1/EUR").session(ukSession))
                .andExpect(status().isForbidden());

        obp.verify();
    }
}
