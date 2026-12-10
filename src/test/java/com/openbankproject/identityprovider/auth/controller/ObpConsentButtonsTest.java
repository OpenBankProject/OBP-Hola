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
import org.springframework.web.client.RestTemplate;

import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The buttons of the OBP consent page beyond the reads: the three payments, Consent info and the
 * mTLS certificate. Each goes out with the consent, the consumer and Hola's own client token, and
 * what OBP-API answers reaches the page. Driven standalone with the outbound RestTemplate
 * intercepted by MockRestServiceServer, so nothing leaves the JVM.
 */
class ObpConsentButtonsTest {

    private static final String OBP = "http://obp.test/obp/v5.1.0";
    private static final String BANK_ID = "bank-under-test";
    private static final String ACCOUNT_ID = "account-under-test";
    private static final String VIEW_ID = "owner";
    private static final String CONSUMER_KEY = "test-consumer-key";
    private static final String CONSENT_ID = "consent-under-test";
    private static final String CLIENT_TOKEN = "hola-client-credentials-token";
    private static final String REQUESTS = OBP + "/banks/" + BANK_ID + "/accounts/" + ACCOUNT_ID + "/" + VIEW_ID
            + "/transaction-request-types/";
    /** The tail main.html appends to every payment call: currency, amount, description, charge policy, date. */
    private static final String TAIL = "/EUR/1/demo-payment/SHARED/20200127";

    private MockMvc mockMvc;
    private MockRestServiceServer obp;
    private MockHttpSession session;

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
        IndexController tokens = mock(IndexController.class);
        when(tokens.getClientCredentialsToken()).thenReturn(CLIENT_TOKEN);
        ReflectionTestUtils.setField(controller, "indexController", tokens);
        String requests = OBP + "/banks/BANK_ID/accounts/ACCOUNT_ID/VIEW_ID/transaction-request-types/";
        ReflectionTestUtils.setField(controller, "makePaymentCouterpartyObp", requests + "COUNTERPARTY/transaction-requests");
        ReflectionTestUtils.setField(controller, "makePaymentSepaObp", requests + "SEPA/transaction-requests");
        ReflectionTestUtils.setField(controller, "makePaymentAccountObp", requests + "ACCOUNT/transaction-requests");
        ReflectionTestUtils.setField(controller, "getConsentByConsentId", OBP + "/consumer/current/consents/CONSENT_ID");
        ReflectionTestUtils.setField(controller, "mtlsClientCertificateInfo", OBP + "/my/mtls/certificate/current");

        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        session = new MockHttpSession();
        SessionData.setConsentId(session, CONSENT_ID);
        SessionData.setBankId(session, BANK_ID);
    }

    private String page(String handler, String payee) {
        return "/" + handler + "/" + BANK_ID + "/" + ACCOUNT_ID + "/" + VIEW_ID + "/" + payee + TAIL;
    }

    @Test
    @DisplayName("a COUNTERPARTY payment posts the counterparty, the amount and the consent")
    void counterpartyPayment() throws Exception {
        obp.expect(requestTo(REQUESTS + "COUNTERPARTY/transaction-requests"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Consent-Id", CONSENT_ID))
                .andExpect(header("Consumer-Key", CONSUMER_KEY))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andExpect(jsonPath("$.to.counterparty_id").value("counterparty-under-test"))
                .andExpect(jsonPath("$.value.currency").value("EUR"))
                .andExpect(jsonPath("$.value.amount").value("1"))
                .andExpect(jsonPath("$.description").value("demo-payment"))
                .andExpect(jsonPath("$.charge_policy").value("SHARED"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":\"COMPLETED\"}"));

        mockMvc.perform(get(page("payment_obp", "counterparty-under-test")).session(session))
                .andExpect(status().isCreated())
                .andExpect(content().json("{\"status\":\"COMPLETED\"}"));
        obp.verify();
    }

    @Test
    @DisplayName("a SEPA payment posts the creditor IBAN")
    void sepaPayment() throws Exception {
        obp.expect(requestTo(REQUESTS + "SEPA/transaction-requests"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Consent-Id", CONSENT_ID))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andExpect(jsonPath("$.to.iban").value("DE72370400440532013112"))
                .andExpect(jsonPath("$.value.amount").value("1"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":\"COMPLETED\"}"));

        mockMvc.perform(get(page("payment_obp_sepa", "DE72370400440532013112")).session(session))
                .andExpect(status().isCreated());
        obp.verify();
    }

    @Test
    @DisplayName("an ACCOUNT payment posts the creditor bank and account")
    void accountPayment() throws Exception {
        obp.expect(requestTo(REQUESTS + "ACCOUNT/transaction-requests"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Consent-Id", CONSENT_ID))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andExpect(jsonPath("$.to.bank_id").value("payee-bank"))
                .andExpect(jsonPath("$.to.account_id").value("payee-account"))
                .andRespond(withStatus(HttpStatus.CREATED).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"status\":\"COMPLETED\"}"));

        mockMvc.perform(get(page("payment_obp_account", "payee-bank/payee-account")).session(session))
                .andExpect(status().isCreated());
        obp.verify();
    }

    @Test
    @DisplayName("a refused payment reaches the page with OBP-API's status and body")
    void refusedPayment() throws Exception {
        String refusal = "{\"code\":400,\"message\":\"OBP-40002: Insufficient authorisation to create TransactionRequest.\"}";
        obp.expect(requestTo(REQUESTS + "SEPA/transaction-requests"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON).body(refusal));

        mockMvc.perform(get(page("payment_obp_sepa", "DE72370400440532013112")).session(session))
                .andExpect(status().isBadRequest())
                .andExpect(content().json(refusal));
        obp.verify();
    }

    @Test
    @DisplayName("a payment OBP-API fails on with a server error reaches the page as that error, not as a 200")
    void failedPayment() throws Exception {
        String failure = "{\"code\":500,\"message\":\"OBP-50000: Unknown Error.\"}";
        String[][] calls = {
                {"payment_obp", "counterparty-under-test", "COUNTERPARTY"},
                {"payment_obp_sepa", "DE72370400440532013112", "SEPA"},
                {"payment_obp_account", "payee-bank/payee-account", "ACCOUNT"},
        };
        for (String[] call : calls) {
            obp.reset();
            obp.expect(requestTo(REQUESTS + call[2] + "/transaction-requests"))
                    .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                            .body(failure));

            mockMvc.perform(get(page(call[0], call[1])).session(session))
                    .andExpect(status().isInternalServerError())
                    .andExpect(content().json(failure));
            obp.verify();
        }
    }

    @Test
    @DisplayName("Consent info asks for this consent as the consumer that holds it")
    void consentInfo() throws Exception {
        obp.expect(requestTo(OBP + "/consumer/current/consents/" + CONSENT_ID))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Consent-Id", CONSENT_ID))
                .andExpect(header("Consumer-Key", CONSUMER_KEY))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andRespond(withSuccess("{\"consent_id\":\"" + CONSENT_ID + "\",\"status\":\"ACCEPTED\"}",
                        MediaType.APPLICATION_JSON));

        String body = mockMvc.perform(get("/consent_info").session(session))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(body).contains(CONSENT_ID).contains("ACCEPTED");
        obp.verify();
    }

    @Test
    @DisplayName("the mTLS certificate button shows OBP-API's answer, a refusal included")
    void mtlsCertificateInfo() throws Exception {
        obp.expect(requestTo(OBP + "/my/mtls/certificate/current"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Consent-Id", CONSENT_ID))
                .andExpect(header("Authorization", "Bearer " + CLIENT_TOKEN))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"code\":400,\"message\":\"OBP-20300: PEM Encoded Certificate issue.\"}"));

        String body = mockMvc.perform(get("/mtls_client_cert_info").session(session))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("OBP-20300");
        obp.verify();
    }
}
