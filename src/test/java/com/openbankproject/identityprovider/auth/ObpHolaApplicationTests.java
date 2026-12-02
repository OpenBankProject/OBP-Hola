package com.openbankproject.identityprovider.auth;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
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
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Starts the whole application, wired as it is in production, against a stand-in that plays both
 * identity providers and OBP-API over real HTTP on a local port, so nothing outside the JVM is needed.
 * It covers what the standalone controller tests cannot: the providers built from oauth2.providers,
 * the request interceptor that applies the "Sign in with" choice, the security filter chain and the
 * Thymeleaf pages. Redis is pointed at a port nobody listens on, as in a deployment without it.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ObpHolaApplicationTests {
    private static final FakeServer FAKE = FakeServer.start();
    private static final int CLOSED_PORT = closedPort();

    private static int closedPort() {
        try (java.net.ServerSocket socket = new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void pointAtTheFakeServer(DynamicPropertyRegistry registry) {
        registry.add("obp.base_url", FAKE::base);
        // Nothing listens here: the call log in Redis is optional and its absence must not matter.
        registry.add("spring.redis.host", () -> "127.0.0.1");
        registry.add("spring.redis.port", () -> String.valueOf(CLOSED_PORT));
        registry.add("oauth2.providers", () -> "obp-oidc,keycloak");
        registry.add("oauth2.provider.obp-oidc.name", () -> "OBP OpenID Connect");
        registry.add("oauth2.provider.obp-oidc.public_url", () -> FAKE.base() + "/obp-oidc");
        registry.add("oauth2.provider.obp-oidc.client_id", () -> "oidc-client");
        registry.add("oauth2.provider.obp-oidc.client_secret", () -> "oidc-secret");
        registry.add("oauth2.provider.keycloak.name", () -> "Keycloak");
        registry.add("oauth2.provider.keycloak.public_url", () -> FAKE.base() + "/keycloak");
        registry.add("oauth2.provider.keycloak.client_id", () -> "kc-client");
        registry.add("oauth2.provider.keycloak.client_secret", () -> "kc-secret");
    }

    @AfterAll
    static void stopTheFakeServer() {
        FAKE.server.stop(0);
    }

    @Resource
    private MockMvc mockMvc;
    @Resource
    private IdentityProviders identityProviders;

    @BeforeEach
    void forgetEarlierCalls() {
        FAKE.calls.clear();
    }

    @Test
    @DisplayName("the application starts with both configured identity providers reachable")
    void contextLoads() {
        assertEquals(2, identityProviders.all().size());
        assertEquals("obp-oidc", identityProviders.getDefault().getId());
        assertTrue(identityProviders.get("obp-oidc").isAvailable());
        assertTrue(identityProviders.get("keycloak").isAvailable());
    }

    @Test
    @DisplayName("the UK v4.0.1 page lists the banks and offers both providers in the Sign in with dialog")
    void pageOffersTheDialog() throws Exception {
        String page = mockMvc.perform(get("/index_uk4")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(page.contains("Test Bank (test-bank)"), "banks come from OBP-API");
        assertTrue(page.contains("id=\"idp-choice\""), "the dialog is on the page");
        assertTrue(page.contains("data-idp=\"obp-oidc\"") && page.contains("data-idp=\"keycloak\""));
        assertTrue(page.contains("OBP OpenID Connect") && page.contains("Keycloak"));
    }

    @Test
    @DisplayName("Create Consent with Keycloak chosen goes to Keycloak for the token and the sign-in, and the choice stays")
    void chosenProviderIsUsedThroughout() throws Exception {
        MockHttpSession session = new MockHttpSession();

        String location = createUkConsent(session, "keycloak");
        assertTrue(location.startsWith(FAKE.base() + "/keycloak/auth?client_id=kc-client&"), location);
        assertEquals(Collections.<String>singletonList("POST /keycloak/token client_id=kc-client"), FAKE.callsTo("/token"));
        assertEquals(Collections.singletonList("POST /open-banking/v4.0.1/aisp/account-access-consents Bearer tpp-keycloak"),
                FAKE.callsTo("/account-access-consents"));

        FAKE.calls.clear();
        location = createUkConsent(session, null);
        assertTrue(location.startsWith(FAKE.base() + "/keycloak/auth?client_id=kc-client&"), location);
    }

    @Test
    @DisplayName("Create Consent without a choice goes to the first provider")
    void defaultProviderWithoutChoice() throws Exception {
        String location = createUkConsent(new MockHttpSession(), null);
        assertTrue(location.startsWith(FAKE.base() + "/obp-oidc/auth?client_id=oidc-client&"), location);
        assertEquals(Collections.<String>singletonList("POST /obp-oidc/token client_id=oidc-client"), FAKE.callsTo("/token"));
    }

    @Test
    @DisplayName("back from the bank, the Berlin Group page shows the payment and its status")
    void mainPageShowsTheReturnedPayment() throws Exception {
        MockHttpSession session = new MockHttpSession();
        com.openbankproject.identityprovider.auth.VO.SessionData.setApiStandard(session, "BerlinGroup");
        com.openbankproject.identityprovider.auth.VO.SessionData.setConsentId(session, "consent-under-test");
        session.setAttribute("bgPaymentId", "pay-1");
        session.setAttribute("bgPaymentOutcome", "authorised");
        session.setAttribute("bgPaymentStatus", "ACCP");

        String page = mockMvc.perform(get("/main").session(session)).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertTrue(page.contains("<span id=\"bg_payment_id\">pay-1</span>"), page);
        assertTrue(page.contains("<span id=\"bg_payment_status\">ACCP</span>"));
        assertTrue(page.contains("<span id=\"bg_payment_outcome\">authorised</span>"));
    }

    @Test
    @DisplayName("a Berlin Group payment is initiated only by a POST carrying the CSRF token, as the page sends it")
    void paymentInitiationNeedsThePageCsrfToken() throws Exception {
        MockHttpSession session = new MockHttpSession();
        com.openbankproject.identityprovider.auth.VO.SessionData.setApiStandard(session, "BerlinGroup");
        com.openbankproject.identityprovider.auth.VO.SessionData.setConsentId(session, "consent-under-test");
        String path = "/initiate_payment_bg/DE02/Creditor/DE01/1/EUR";

        mockMvc.perform(get(path).session(session));
        mockMvc.perform(post(path).session(session)).andExpect(status().isForbidden());
        assertTrue(FAKE.callsTo("/sepa-credit-transfers").isEmpty(), "nothing reaches OBP-API without the token");

        mockMvc.perform(post(path).session(session)
                .cookie(new Cookie("XSRF-TOKEN", "csrf-under-test")).header("X-XSRF-TOKEN", "csrf-under-test"))
                .andExpect(status().isOk());
        assertEquals(Collections.singletonList("POST /berlin-group/v1.3/payments/sepa-credit-transfers Bearer tpp-obp-oidc"),
                FAKE.callsTo("/sepa-credit-transfers"));
    }

    /** Submits the UK v4.0.1 form the way the browser does, CSRF cookie and header included. */
    private String createUkConsent(MockHttpSession session, String identityProvider) throws Exception {
        MockHttpServletRequestBuilder form = post("/request_consents_uk4").session(session)
                .cookie(new Cookie("XSRF-TOKEN", "csrf-under-test")).header("X-XSRF-TOKEN", "csrf-under-test")
                .param("bank", "test-bank").param("consents", "ReadAccountsBasic")
                .param("transaction_from_time", "2026-01-01T00:00:00")
                .param("transaction_to_time", "2026-12-31T00:00:00")
                .param("expiration_time", "2027-01-31T00:00:00");
        if (identityProvider != null) {
            form.param("identity_provider", identityProvider);
        }
        return mockMvc.perform(form).andExpect(status().is3xxRedirection())
                .andReturn().getResponse().getRedirectedUrl();
    }

    /** Both identity providers (discovery, token endpoint) and the few OBP-API calls these tests make. */
    static class FakeServer {
        final HttpServer server;
        final List<String> calls = Collections.synchronizedList(new ArrayList<>());

        private FakeServer(HttpServer server) {
            this.server = server;
        }

        static FakeServer start() {
            try {
                HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
                FakeServer fake = new FakeServer(server);
                server.createContext("/", fake::handle);
                server.start();
                return fake;
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        List<String> callsTo(String pathSuffix) {
            List<String> matching = new ArrayList<>();
            synchronized (calls) {
                for (String call : calls) {
                    if (call.split(" ")[1].endsWith(pathSuffix)) {
                        matching.add(call);
                    }
                }
            }
            return matching;
        }

        private void handle(HttpExchange exchange) throws IOException {
            String method = exchange.getRequestMethod();
            String path = exchange.getRequestURI().getPath();
            String body = read(exchange.getRequestBody());
            for (String provider : new String[]{"obp-oidc", "keycloak"}) {
                String root = base() + "/" + provider;
                if (path.equals("/" + provider + "/.well-known/openid-configuration")) {
                    respond(exchange, 200, "{\"issuer\":\"" + root + "\",\"authorization_endpoint\":\"" + root + "/auth\","
                            + "\"token_endpoint\":\"" + root + "/token\",\"jwks_uri\":\"" + root + "/jwks\"}");
                    return;
                }
                if (path.equals("/" + provider + "/token") && "POST".equals(method)) {
                    calls.add("POST " + path + " client_id=" + formValue(body, "client_id"));
                    respond(exchange, 200, "{\"access_token\":\"tpp-" + provider + "\",\"token_type\":\"Bearer\"}");
                    return;
                }
            }
            if (path.equals("/obp/v5.1.0/banks")) {
                respond(exchange, 200, "{\"banks\":[{\"id\":\"test-bank\",\"short_name\":\"Test\",\"full_name\":\"Test Bank\"}]}");
            } else if (path.equals("/open-banking/v4.0.1/aisp/account-access-consents") && "POST".equals(method)) {
                String authorization = exchange.getRequestHeaders().getFirst("Authorization");
                calls.add("POST " + path + " " + authorization);
                respond(exchange, 201, "{\"Data\":{\"ConsentId\":\"consent-under-test\",\"Status\":\"AwaitingAuthorisation\"}}");
            } else if (path.equals("/berlin-group/v1.3/payments/sepa-credit-transfers") && "POST".equals(method)) {
                calls.add("POST " + path + " " + exchange.getRequestHeaders().getFirst("Authorization"));
                respond(exchange, 201, "{\"transactionStatus\":\"RCVD\",\"paymentId\":\"pay-1\"}");
            } else {
                // Anything else, such as the health checks Hola runs in the background, is simply absent.
                respond(exchange, 404, "{}");
            }
        }

        private static String formValue(String form, String name) throws IOException {
            for (String pair : form.split("&")) {
                String[] parts = pair.split("=", 2);
                if (parts.length == 2 && parts[0].equals(name)) {
                    return URLDecoder.decode(parts[1], "UTF-8");
                }
            }
            return null;
        }

        private static String read(InputStream in) throws IOException {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) > 0; ) {
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }

        private static void respond(HttpExchange exchange, int status, String json) throws IOException {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        }
    }
}
