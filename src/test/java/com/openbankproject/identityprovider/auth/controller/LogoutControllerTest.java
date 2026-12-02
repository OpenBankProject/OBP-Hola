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
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

/**
 * Hola's logout: its own session always ends, the refresh token is revoked where the provider can,
 * and the browser goes to the provider's end-session endpoint where it has one (Keycloak) or back
 * to Hola (OBP-OIDC). A provider that refuses or cannot be reached must not leave the visitor on an
 * error page.
 */
class LogoutControllerTest {

    private static final String IDP = "https://idp.test/realms/obp";
    private static final String HOLA = "https://hola.test/main.html";
    private static final String ENCODED_HOLA = "https%3A%2F%2Fhola.test%2Fmain.html";

    private RestTemplate restTemplate;
    private MockRestServiceServer idp;
    private MockMvc mockMvc;
    private MockHttpSession session;

    @BeforeEach
    void setUp() {
        restTemplate = new RestTemplate();
        idp = MockRestServiceServer.bindTo(restTemplate).build();
        IdentityProviderConfig provider = new IdentityProviderConfig("keycloak", "Keycloak", IDP, "hola-client",
                "hola-secret", null, null, HOLA, restTemplate);
        LogoutController controller = new LogoutController();
        ReflectionTestUtils.setField(controller, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(controller, "identityProviders",
                new IdentityProviders(Collections.singletonList(provider)));
        mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        session = new MockHttpSession();
        SessionData.setIdToken(session, "id-token-under-test");
        SessionData.setState(session, "state-under-test");
    }

    private void discovery(String extra) {
        idp.expect(requestTo(IDP + "/.well-known/openid-configuration"))
                .andRespond(withSuccess("{\"issuer\":\"" + IDP + "\",\"authorization_endpoint\":\"" + IDP + "/auth\","
                        + "\"token_endpoint\":\"" + IDP + "/token\"" + extra + "}", MediaType.APPLICATION_JSON));
    }

    @Test
    @DisplayName("with an end-session endpoint the browser is sent there with the id token and Hola's return address")
    void endSession() throws Exception {
        discovery(",\"end_session_endpoint\":\"" + IDP + "/logout\"");

        mockMvc.perform(get("/logout").session(session))
                .andExpect(redirectedUrl(IDP + "/logout?state=state-under-test&post_logout_redirect_uri=" + ENCODED_HOLA
                        + "&id_token_hint=id-token-under-test"));
        assertThat(session.isInvalid()).isTrue();
        idp.verify();
    }

    @Test
    @DisplayName("without an end-session endpoint the browser goes back to Hola")
    void noEndSession() throws Exception {
        discovery("");

        mockMvc.perform(get("/logout").session(session))
                .andExpect(redirectedUrl(HOLA + "?post_logout_redirect_uri=" + ENCODED_HOLA));
        assertThat(session.isInvalid()).isTrue();
        idp.verify();
    }

    @Test
    @DisplayName("a refresh token is revoked at the provider's revocation endpoint")
    void refreshTokenIsRevoked() throws Exception {
        discovery(",\"revocation_endpoint\":\"" + IDP + "/revoke\"");
        idp.expect(requestTo(IDP + "/revoke"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("token=refresh-under-test")))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        SessionData.setRefreshToken(session, "refresh-under-test");

        mockMvc.perform(get("/logout").session(session))
                .andExpect(redirectedUrl(HOLA + "?post_logout_redirect_uri=" + ENCODED_HOLA));
        idp.verify();
    }

    @Test
    @DisplayName("a provider that refuses the revocation does not stop the logout")
    void refusedRevocation() throws Exception {
        discovery(",\"revocation_endpoint\":\"" + IDP + "/revoke\",\"end_session_endpoint\":\"" + IDP + "/logout\"");
        idp.expect(requestTo(IDP + "/revoke"))
                .andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\":\"invalid_token\"}"));
        SessionData.setRefreshToken(session, "refresh-under-test");

        mockMvc.perform(get("/logout").session(session))
                .andExpect(redirectedUrl(IDP + "/logout?state=state-under-test&post_logout_redirect_uri=" + ENCODED_HOLA
                        + "&id_token_hint=id-token-under-test"));
        assertThat(session.isInvalid()).isTrue();
        idp.verify();
    }

    @Test
    @DisplayName("a provider that cannot be reached still lets the visitor log out of Hola")
    void unreachableProvider() throws Exception {
        idp.expect(requestTo(IDP + "/.well-known/openid-configuration"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        mockMvc.perform(get("/logout").session(session))
                .andExpect(redirectedUrl(HOLA + "?post_logout_redirect_uri=" + ENCODED_HOLA));
        assertThat(session.isInvalid()).isTrue();
        idp.verify();
    }

    @Test
    @DisplayName("a refresh token is not sent anywhere when the provider has no revocation endpoint")
    void noRevocationEndpoint() throws Exception {
        SessionData.setRefreshToken(session, "refresh-token-under-test");
        discovery(",\"end_session_endpoint\":\"" + IDP + "/logout\"");

        mockMvc.perform(get("/logout").session(session))
                .andExpect(redirectedUrl(IDP + "/logout?state=state-under-test&post_logout_redirect_uri=" + ENCODED_HOLA
                        + "&id_token_hint=id-token-under-test"));
        idp.verify();
        assertThat(session.isInvalid()).isTrue();
    }

    @Test
    @DisplayName("without an id token to hint with, the browser goes back to Hola even when the provider has an end-session endpoint")
    void endSessionNeedsTheIdToken() throws Exception {
        SessionData.setIdToken(session, null);
        discovery(",\"end_session_endpoint\":\"" + IDP + "/logout\"");

        mockMvc.perform(get("/logout").session(session))
                .andExpect(redirectedUrl(HOLA + "?post_logout_redirect_uri=" + ENCODED_HOLA));
        idp.verify();
    }
}
