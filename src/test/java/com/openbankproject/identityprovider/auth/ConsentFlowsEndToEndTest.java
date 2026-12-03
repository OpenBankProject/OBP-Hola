package com.openbankproject.identityprovider.auth;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import com.openbankproject.identityprovider.auth.util.PKCEUtil;
import com.openbankproject.testsupport.FakeUpstream;
import com.openbankproject.testsupport.IdTokens;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import javax.annotation.Resource;
import javax.servlet.http.Cookie;
import java.io.IOException;
import java.net.URLDecoder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Every consent flow walked through the whole application, wired as in production, the way a browser
 * walks it: the consent form, the redirect to the identity provider, the return to Hola, the main page
 * and the data reads. The identity provider and OBP-API are played by a local HTTP stand-in, so the
 * application's own HTTP client and its interceptors are on the path too.
 *
 * Across all of it one rule is checked: Hola reads the PSU's data only through the consent. Every
 * call to OBP-API carries Hola's own client-credentials token, the only token Hola ever asks the
 * provider for, and a token of the PSU's (here passed back next to the id_token) is never sent.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ConsentFlowsEndToEndTest {
    private static final String CLIENT_ID = "hola-client";
    private static final String CLIENT_TOKEN = "hola-client-token";
    private static final String PSU_TOKEN = "psu-access-token";
    private static final String REDIRECT_URI = "http://hola.test/main.html";
    private static final RSAKey PROVIDER_KEY = providerKey();
    private static final FakeUpstream FAKE = FakeUpstream.start();
    private static final int CLOSED_PORT = closedPort();

    private static RSAKey providerKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("provider-key").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static int closedPort() {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String idp() {
        return FAKE.base() + "/idp";
    }

    @DynamicPropertySource
    static void wire(DynamicPropertyRegistry registry) {
        routes();
        registry.add("obp.base_url", FAKE::base);
        registry.add("spring.redis.host", () -> "127.0.0.1");
        registry.add("spring.redis.port", () -> String.valueOf(CLOSED_PORT));
        registry.add("oauth2.public_url", ConsentFlowsEndToEndTest::idp);
        registry.add("oauth2.client_id", () -> CLIENT_ID);
        registry.add("oauth2.client_secret", () -> "hola-secret");
        registry.add("oauth2.redirect_uri", () -> REDIRECT_URI);
        registry.add("show_unhandled_errors", () -> "true");
    }

    private static void routes() {
        String idp = idp();
        FAKE.on("GET", "/idp/.well-known/openid-configuration", 200,
                "{\"issuer\":\"" + idp + "\",\"authorization_endpoint\":\"" + idp + "/auth\",\"token_endpoint\":\"" + idp
                        + "/token\",\"jwks_uri\":\"" + idp + "/jwks\",\"end_session_endpoint\":\"" + idp + "/logout\"}");
        FAKE.on("POST", "/idp/token", call -> "client_credentials".equals(call.formValue("grant_type"))
                ? new FakeUpstream.Reply(200, "{\"access_token\":\"" + CLIENT_TOKEN + "\",\"token_type\":\"Bearer\"}")
                : new FakeUpstream.Reply(400, "{\"error\":\"unsupported_grant_type\"}"));
        FAKE.on("GET", "/idp/jwks", 200, new JWKSet(PROVIDER_KEY.toPublicJWK()).toString());

        FAKE.on("GET", "/obp/v5.1.0/banks", 200,
                "{\"banks\":[{\"id\":\"test-bank\",\"short_name\":\"Test\",\"full_name\":\"Test Bank\"}]}");
        FAKE.on("POST", "/open-banking/v3.1/account-access-consents", call -> call.body.contains("refusing-bank")
                ? new FakeUpstream.Reply(400, "{\"code\":400,\"message\":\"OBP-35001: Consent not found.\"}")
                : new FakeUpstream.Reply(201, "{\"Data\":{\"ConsentId\":\"uk31-consent\",\"Status\":\"AwaitingAuthorisation\"}}"));
        FAKE.on("POST", "/open-banking/v4.0.1/aisp/account-access-consents", 201,
                "{\"Data\":{\"ConsentId\":\"uk4-consent\",\"Status\":\"AwaitingAuthorisation\"}}");
        FAKE.on("GET", "/open-banking/v4.0.1/aisp/account-access-consents/uk4-consent", 200,
                "{\"Data\":{\"ConsentId\":\"uk4-consent\",\"Status\":\"Authorised\",\"ExpirationDateTime\":\"2027-01-31T00:00:00Z\","
                        + "\"Permissions\":[\"ReadAccountsBasic\",\"ReadAccountsBasic\",\"ReadBalances\"]}}");
        String ukAccounts = "{\"Data\":{\"Account\":[{\"AccountId\":\"acc-1\"}]}}";
        FAKE.on("GET", "/open-banking/v3.1/accounts", 200, ukAccounts);
        FAKE.on("GET", "/open-banking/v4.0.1/aisp/accounts", 200, ukAccounts);

        FAKE.on("POST", "/berlin-group/v1.3/consents", 201, "{\"consentId\":\"bg-consent\",\"consentStatus\":\"received\","
                + "\"_links\":{\"scaRedirect\":{\"href\":\"" + FAKE.base() + "/portal/confirm-consent\"}}}");
        FAKE.on("GET", "/berlin-group/v1.3/consents/bg-consent", 200,
                "{\"consentStatus\":\"valid\",\"frequencyPerDay\":4,\"validUntil\":\"2027-01-31\",\"recurringIndicator\":true}");
        FAKE.on("GET", "/berlin-group/v1.3/accounts", 200, "{\"accounts\":[{\"resourceId\":\"acc-1\"}]}");
        FAKE.on("POST", "/berlin-group/v1.3/payments/sepa-credit-transfers", 201,
                "{\"transactionStatus\":\"RCVD\",\"paymentId\":\"pay-1\"}");
        FAKE.on("GET", "/berlin-group/v1.3/payments/sepa-credit-transfers/pay-1/status", 200, "{\"transactionStatus\":\"ACCP\"}");

        FAKE.on("POST", "/obp/v5.1.0/consumer/consent-requests", 201, "{\"consent_request_id\":\"cr-obp\"}");
        FAKE.on("POST", "/obp/v5.1.0/consumer/vrp-consent-requests", 201, "{\"consent_request_id\":\"cr-vrp\"}");
        FAKE.on("GET", "/obp/v5.1.0/consumer/consent-requests/cr-obp/consents", 200,
                "{\"consent_id\":\"obp-consent\",\"status\":\"ACCEPTED\"}");
        FAKE.on("GET", "/obp/v5.1.0/consumer/consent-requests/cr-vrp/consents", 200,
                "{\"consent_id\":\"vrp-consent\",\"status\":\"ACCEPTED\"}");
        FAKE.on("GET", "/obp/v5.1.0/banks/test-bank/accounts/private", 200, "{\"accounts\":[{\"id\":\"acc-1\"}]}");
        FAKE.on("POST", "/obp/v5.1.0/banks/test-bank/accounts/acc-1/owner/transaction-request-types/COUNTERPARTY/transaction-requests",
                201, "{\"id\":\"tr-1\",\"status\":\"COMPLETED\"}");
    }

    @AfterAll
    static void stop() {
        FAKE.close();
    }

    @Resource
    private MockMvc mockMvc;

    private MockHttpSession session;

    @BeforeEach
    void freshBrowser() {
        session = new MockHttpSession();
        FAKE.clearCalls();
    }

    @Test
    @DisplayName("UK v3.1: form, provider, callback, accounts -- the consent and Hola's token go to OBP-API, never the PSU's")
    void ukV31Flow() throws Exception {
        assertThat(page("/index_uk")).contains("Test Bank").contains("ReadAccountsBasic").doesNotContain("value=\"openid\"");

        Map<String, String> authorization = submit("/request_consents", ukForm("test-bank"));
        assertThat(authorization.get("api_standard")).isEqualTo("UKOpenBanking");
        assertThat(authorization.get("consent_id")).isEqualTo("uk31-consent");
        satisfy(FAKE.onlyCallTo("POST", "/open-banking/v3.1/account-access-consents"), c -> {
                    assertThat(c.header("Authorization")).isEqualTo("Bearer " + CLIENT_TOKEN);
                    assertThat(c.body).contains("\"Permissions\":[\"ReadAccountsBasic\"]")
                            .contains("\"ExpirationDateTime\":\"2027-01-31T00:00:00Z\"");
                });

        returnFromTheProvider(authorization, "uk31-consent");
        assertThat(page("/main")).contains("uk31-consent");

        mockMvc.perform(get("/account").session(session)).andExpect(status().isOk());
        satisfy(FAKE.onlyCallTo("GET", "/open-banking/v3.1/accounts"), c -> {
            assertThat(c.header("Consent-Id")).isEqualTo("uk31-consent");
            assertThat(c.header("Consumer-Key")).isEqualTo(CLIENT_ID);
            assertThat(c.header("Authorization")).isEqualTo("Bearer " + CLIENT_TOKEN);
        });
        assertOnlyHolasTokenWasUsed();
    }

    @Test
    @DisplayName("UK v4.0.1: the main page shows the live consent, and the reads present that consent")
    void ukV401Flow() throws Exception {
        assertThat(page("/index_uk4")).contains("Test Bank");
        Map<String, String> authorization = submit("/request_consents_uk4", ukForm("test-bank"));
        assertThat(authorization.get("api_standard")).isEqualTo("UKOpenBankingV401");

        returnFromTheProvider(authorization, "uk4-consent");
        String main = page("/main");
        assertThat(main).contains("data-testid=\"uk4-consent-status\">Authorised<")
                .contains("[ReadAccountsBasic, ReadBalances]")
                .contains("data-uk4-permissions=\"ReadAccountsBasic,ReadBalances\"");
        satisfy(FAKE.onlyCallTo("GET", "/open-banking/v4.0.1/aisp/account-access-consents/uk4-consent"), c -> assertThat(c.header("Consent-Id")).isEqualTo("uk4-consent"));

        mockMvc.perform(get("/account_uk4").session(session)).andExpect(status().isOk());
        satisfy(FAKE.onlyCallTo("GET", "/open-banking/v4.0.1/aisp/accounts"),
                c -> assertThat(c.header("Consent-Id")).isEqualTo("uk4-consent"));
        assertOnlyHolasTokenWasUsed();
    }

    @Test
    @DisplayName("OBP: the provider does not echo the consent, so Hola asks OBP-API which consent the request produced")
    void obpFlow() throws Exception {
        assertThat(page("/index_obp")).contains("Test Bank");
        Map<String, String> authorization = submit("/request_consents_obp", obpForm());
        assertThat(authorization).containsEntry("consent_request_id", "cr-obp").containsEntry("consent_id", "None")
                .containsEntry("api_standard", "OBP").containsEntry("everything_indicator", "true");

        returnFromTheProvider(authorization, null);
        satisfy(FAKE.onlyCallTo("GET", "/obp/v5.1.0/consumer/consent-requests/cr-obp/consents"),
                c -> assertThat(c.header("Authorization")).isEqualTo("Bearer " + CLIENT_TOKEN));
        assertThat(page("/main")).contains("obp-consent");

        mockMvc.perform(get("/account_obp").session(session)).andExpect(status().isOk());
        satisfy(FAKE.onlyCallTo("GET", "/obp/v5.1.0/banks/test-bank/accounts/private"),
                c -> assertThat(c.header("Consent-Id")).isEqualTo("obp-consent"));
        assertOnlyHolasTokenWasUsed();
    }

    @Test
    @DisplayName("OBP VRP: back through the consent callback, then a payment made under the consent")
    void vrpFlow() throws Exception {
        assertThat(page("/index_obp_vrp")).contains("Test Bank");
        Map<String, String> authorization = submit("/request_consents_obp_vrp", vrpForm());
        assertThat(authorization).containsEntry("consent_request_id", "cr-vrp");
        satisfy(FAKE.onlyCallTo("POST", "/obp/v5.1.0/consumer/vrp-consent-requests"),
                c -> assertThat(c.body).contains("\"counterparty_name\":\"Payee\"")
                        .contains("\"max_yearly_amount\":\"1000\"").contains("\"max_number_of_monthly_transactions\":2"));

        mockMvc.perform(get("/main.html").session(session).param("consent_status", "ACCEPTED")
                        .param("consent_id", "vrp-consent").param("state", authorization.get("state")))
                .andExpect(redirectedUrl("/main"));
        assertThat(SessionData.getConsentId(session)).isEqualTo("vrp-consent");

        mockMvc.perform(get("/payment_obp/test-bank/acc-1/owner/cp-1/EUR/1.00/rent/SHARED/2026-12-31").session(session))
                .andExpect(status().isCreated());
        satisfy(FAKE.onlyCallTo("POST",
                "/obp/v5.1.0/banks/test-bank/accounts/acc-1/owner/transaction-request-types/COUNTERPARTY/transaction-requests"),
                c -> assertThat(c.header("Consent-Id")).isEqualTo("vrp-consent"));
        assertOnlyHolasTokenWasUsed();
    }

    @Test
    @DisplayName("Berlin Group: SCA at the bank, the consent shown, reads with Consent-ID, a payment authorised at the bank")
    void berlinGroupFlow() throws Exception {
        assertThat(page("/index_bg")).contains("Test Bank").contains("ReadAccountsBerlinGroup");

        String sca = mockMvc.perform(withCsrf(post("/request_consents_bg").session(session)
                        .param("bank", "test-bank").param("iban", "DE89 3704 0044 0532 0130 00, DE02")
                        .param("consents", "ReadAccountsBerlinGroup", "ReadBalancesBerlinGroup")
                        .param("recurring_indicator", "true").param("frequency_per_day", "4")
                        .param("expiration_time", "2027-01-31T00:00:00")))
                .andExpect(status().is3xxRedirection()).andReturn().getResponse().getRedirectedUrl();
        assertThat(sca).isEqualTo(FAKE.base() + "/portal/confirm-consent");
        satisfy(FAKE.onlyCallTo("POST", "/berlin-group/v1.3/consents"), c -> {
            assertThat(c.header("TPP-Redirect-URI")).isEqualTo(REDIRECT_URI);
            assertThat(c.header("X-Request-ID")).isNotBlank();
            assertThat(c.body).contains("\"iban\":\"DE89370400440532013000\"").contains("\"validUntil\":\"2027-01-31\"");
        });

        // The bank sends the PSU back to the redirect URI, Hola's main page, with nothing on the URL.
        String main = page("/main.html");
        assertThat(main).contains("bg-consent").contains("valid").contains("2027-01-31");

        mockMvc.perform(get("/account_bg").session(session).with(r -> {
            r.setRemoteAddr("192.0.2.10");
            return r;
        })).andExpect(status().isOk());
        satisfy(FAKE.onlyCallTo("GET", "/berlin-group/v1.3/accounts"), c -> {
            assertThat(c.header("Consent-ID")).isEqualTo("bg-consent");
            assertThat(c.header("PSU-IP-Address")).isEqualTo("192.0.2.10");
            assertThat(c.header("X-Request-ID")).isNotBlank();
        });

        mockMvc.perform(withCsrf(post("/initiate_payment_bg/DE02/Creditor/DE89370400440532013000/1.00/EUR").session(session)))
                .andExpect(status().isOk());
        satisfy(FAKE.onlyCallTo("POST", "/berlin-group/v1.3/payments/sepa-credit-transfers"),
                c -> {
                    assertThat(c.header("Consent-ID")).isNull();
                    assertThat(c.header("TPP-Redirect-URI")).isEqualTo("http://hola.test/bg-payment-return");
                });
        mockMvc.perform(get("/bg-payment-return").session(session)).andExpect(redirectedUrl("/main"));
        assertThat(page("/main")).contains("<span id=\"bg_payment_status\">ACCP</span>");
        assertOnlyHolasTokenWasUsed();
    }

    @Test
    @DisplayName("a consent form posted without the page's CSRF token is refused before anything is lodged")
    void consentFormNeedsTheCsrfToken() throws Exception {
        MockHttpServletRequestBuilder form = post("/request_consents_uk4").session(session);
        ukForm("test-bank").forEach(form::param);
        mockMvc.perform(form).andExpect(status().isForbidden());
        assertThat(FAKE.callsTo("POST", "/open-banking/v4.0.1/aisp/account-access-consents")).isEmpty();
    }

    @Test
    @DisplayName("OBP-API refusing the consent is shown on the error page with OBP's status and message")
    void refusedConsentIsShown() throws Exception {
        MockHttpServletRequestBuilder form = withCsrf(post("/request_consents").session(session));
        ukForm("refusing-bank").forEach(form::param);
        String page = mockMvc.perform(form).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("400 BAD_REQUEST").contains("OBP-35001: Consent not found.");
    }

    @Test
    @DisplayName("a consent form without a permission ticked gets a readable error page")
    void formWithoutPermissionIsExplained() throws Exception {
        String page = mockMvc.perform(withCsrf(post("/request_consents_uk4").session(session).param("bank", "test-bank")
                        .param("transaction_from_time", "2026-01-01T00:00:00").param("transaction_to_time", "2026-12-31T00:00:00")
                        .param("expiration_time", "2027-01-31T00:00:00")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("make sure at least one is selected");
    }

    @Test
    @DisplayName("a consent status taken from the URL is shown as text, never as markup")
    void consentStatusFromTheUrlIsEscaped() throws Exception {
        String page = mockMvc.perform(get("/main.html").session(session)
                        .param("consent_status", "<img src=x onerror=alert(1)>").param("consent_id", "c"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).doesNotContain("<img src=x").contains("&lt;img src=x onerror=alert(1)&gt;");
    }

    @Test
    @DisplayName("an error passed back to Hola on the referring URL is shown as text, never as markup")
    void errorOnTheRefererIsEscaped() throws Exception {
        String page = mockMvc.perform(get("/index").header("Referer",
                        "http://hola.test/index.html?error=access_denied&error_description=%3Cscript%3Ealert(1)%3C%2Fscript%3E"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertThat(page).contains("error=access_denied").contains("&lt;script&gt;alert(1)&lt;/script&gt;")
                .doesNotContain("<script>alert(1)");
    }

    @Test
    @DisplayName("coming back to the provider's callback a second time (browser Back) lands on the main page again")
    void repeatedCallbackGoesToTheMainPage() throws Exception {
        Map<String, String> authorization = submit("/request_consents_uk4", ukForm("test-bank"));
        String callback = returnFromTheProvider(authorization, "uk4-consent");

        mockMvc.perform(get(callback).session(session)).andExpect(redirectedUrl("/main"));
        assertThat(SessionData.getConsentId(session)).isEqualTo("uk4-consent");
    }

    @Test
    @DisplayName("logout ends Hola's session and sends the browser to the provider's end-session endpoint")
    void logout() throws Exception {
        Map<String, String> authorization = submit("/request_consents_uk4", ukForm("test-bank"));
        returnFromTheProvider(authorization, "uk4-consent");
        String idToken = SessionData.getIdToken(session);

        String location = mockMvc.perform(get("/logout").session(session)).andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        assertThat(location).startsWith(idp() + "/logout?state=" + authorization.get("state"))
                .contains("post_logout_redirect_uri=http%3A%2F%2Fhola.test%2Fmain.html").endsWith("&id_token_hint=" + idToken);
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    @DisplayName("the start page lists the configured standards, and each consent page renders")
    void pagesRender() throws Exception {
        assertThat(page("/")).contains("/index_uk.html").contains("/index_uk4.html").contains("/index_bg.html")
                .contains("/index_obp.html").contains("/index_obp_vrp.html");
        assertThat(page("/consents")).contains("Test Bank");
        mockMvc.perform(get("/no-such-page")).andExpect(status().isNotFound());
    }

    // ---------------------------------------------------------------------------------------------

    private String page(String path) throws Exception {
        return mockMvc.perform(get(path).session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    private static MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder request) {
        return request.cookie(new Cookie("XSRF-TOKEN", "csrf-under-test")).header("X-XSRF-TOKEN", "csrf-under-test");
    }

    private static Map<String, String> ukForm(String bank) {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("bank", bank);
        form.put("consents", "ReadAccountsBasic");
        form.put("transaction_from_time", "2026-01-01T00:00:00");
        form.put("transaction_to_time", "2026-12-31T00:00:00");
        form.put("expiration_time", "2027-01-31T00:00:00");
        return form;
    }

    private static Map<String, String> obpForm() {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("bank", "test-bank");
        form.put("time_to_live_in_seconds", "3600");
        form.put("valid_from", "2026-12-02T10:00:00");
        form.put("everything_indicator", "true");
        for (String suffix : new String[]{"", "_2"}) {
            form.put("permission_routing_scheme" + suffix, "");
            form.put("permission_routing_address" + suffix, "");
            form.put("permission_view_id" + suffix, "");
        }
        return form;
    }

    private static Map<String, String> vrpForm() {
        Map<String, String> form = new LinkedHashMap<>();
        form.put("bank", "test-bank");
        form.put("time_to_live_in_seconds", "3600");
        form.put("valid_from", "2026-12-02T10:00:00");
        form.put("email", "psu@example.com");
        form.put("phone_number", "+490000000000");
        form.put("from_bank_routing_scheme", "OBP");
        form.put("from_bank_routing_address", "test-bank");
        form.put("from_routing_scheme", "OBP");
        form.put("from_routing_address", "acc-1");
        form.put("to_bank_routing_scheme", "OBP");
        form.put("to_bank_routing_address", "test-bank");
        form.put("to_branch_routing_scheme", "");
        form.put("to_branch_routing_address", "");
        form.put("to_routing_scheme", "OBP");
        form.put("to_routing_address", "acc-2");
        form.put("counterparty_name", "Payee");
        form.put("currency", "EUR");
        form.put("max_single_amount", "10");
        form.put("max_monthly_amount", "100");
        form.put("max_yearly_amount", "1000");
        form.put("max_number_of_monthly_transactions", "2");
        form.put("max_number_of_yearly_transactions", "12");
        form.put("max_total_amount", "1000");
        form.put("max_number_of_transactions", "12");
        return form;
    }

    /**
     * Posts a consent form as the browser does and follows nothing: returns the query of the redirect
     * to the provider's authorization endpoint, after checking the parts every flow shares.
     */
    private Map<String, String> submit(String path, Map<String, String> form) throws Exception {
        MockHttpServletRequestBuilder request = withCsrf(post(path).session(session));
        form.forEach(request::param);
        String location = mockMvc.perform(request).andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
        assertThat(location).startsWith(idp() + "/auth?client_id=" + CLIENT_ID + "&");
        Map<String, String> query = new LinkedHashMap<>();
        for (String pair : location.substring(location.indexOf('?') + 1).split("&")) {
            String[] parts = pair.split("=", 2);
            query.put(parts[0], parts.length == 2 ? parts[1] : "");
        }
        assertThat(query).containsEntry("response_type", "code+id_token")
                .containsEntry("redirect_uri", "http%3A%2F%2Fhola.test%2Fmain.html")
                .containsEntry("bank_id", "test-bank")
                .containsEntry("code_challenge_method", "S256")
                .containsEntry("state", SessionData.getState(session))
                .containsEntry("nonce", SessionData.getNonce(session))
                .containsEntry("code_challenge", PKCEUtil.generateCodeChallenge(SessionData.getCodeVerifier(session)));
        assertThat(URLDecoder.decode(query.get("scope").replace("+", "%20"), "UTF-8")).startsWith("openid offline");
        return query;
    }

    /**
     * The provider sends the PSU back with code, a signed id_token and the state, plus an access token
     * of the PSU's that Hola must leave alone. Returns the callback URL.
     */
    private String returnFromTheProvider(Map<String, String> authorization, String consentId) throws Exception {
        IdTokens.Claims claims = new IdTokens.Claims();
        claims.issuer = idp();
        claims.clientId = CLIENT_ID;
        claims.nonce = authorization.get("nonce");
        claims.code = "code-under-test";
        claims.state = authorization.get("state");
        claims.accessToken = PSU_TOKEN;
        claims.consentId = consentId;
        String idToken = IdTokens.sign(PROVIDER_KEY, claims);
        String callback = "/main.html?code=code-under-test&id_token=" + idToken + "&access_token=" + PSU_TOKEN
                + "&state=" + authorization.get("state");
        mockMvc.perform(get(callback).session(session)).andExpect(redirectedUrl("/main"));
        return callback;
    }

    private static void satisfy(FakeUpstream.Call call, java.util.function.Consumer<FakeUpstream.Call> check) {
        check.accept(call);
    }

    /** Hola asked the provider only for its own client-credentials token, and never sent the PSU's. */
    private static void assertOnlyHolasTokenWasUsed() {
        List<FakeUpstream.Call> calls = FAKE.calls();
        assertThat(calls).isNotEmpty();
        for (FakeUpstream.Call call : calls) {
            if (call.path.equals("/idp/token")) {
                assertThat(call.formValue("grant_type")).as(call.toString()).isEqualTo("client_credentials");
            } else if (call.header("Authorization") != null) {
                assertThat(call.header("Authorization")).as(call.toString()).isEqualTo("Bearer " + CLIENT_TOKEN);
            }
            assertThat(call.headers().toString() + call.body).as(call.toString()).doesNotContain(PSU_TOKEN);
        }
    }
}
