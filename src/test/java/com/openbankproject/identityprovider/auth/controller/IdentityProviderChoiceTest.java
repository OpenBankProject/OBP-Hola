package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/**
 * The provider the visitor picks decides where the whole flow goes: Hola's client-credentials token
 * comes from that provider's token endpoint with that provider's client, and the browser is sent to
 * that provider's authorization endpoint. The choice arrives with the consent form as identity_provider;
 * a visitor who picked nothing gets the first provider.
 */
class IdentityProviderChoiceTest {
    private static final String CONSENT_REQUEST_URL = "http://obp.test/obp/v5.1.0/consumer/consent-requests";

    private MockMvc mockMvc;
    private MockRestServiceServer server;

    private static IdentityProviderConfig provider(String id, String clientId, String base, RestTemplate restTemplate) {
        WellKnown wellKnown = new WellKnown();
        wellKnown.issuer = base;
        wellKnown.authorizationEndpoint = base + "/auth";
        wellKnown.tokenEndpoint = base + "/token";
        IdentityProviderConfig provider = new IdentityProviderConfig();
        ReflectionTestUtils.setField(provider, "id", id);
        ReflectionTestUtils.setField(provider, "name", id);
        ReflectionTestUtils.setField(provider, "clientId", clientId);
        ReflectionTestUtils.setField(provider, "clientSecret", clientId + "-secret");
        ReflectionTestUtils.setField(provider, "redirectUri", "http://hola.test/main.html");
        ReflectionTestUtils.setField(provider, "openIDConfiguration", wellKnown);
        ReflectionTestUtils.setField(provider, "restTemplate", restTemplate);
        return provider;
    }

    @BeforeEach
    void setUp() {
        RestTemplate restTemplate = new RestTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        IdentityProviders providers = new IdentityProviders(Arrays.asList(
                provider("obp-oidc", "oidc-client", "http://oidc.test", restTemplate),
                provider("keycloak", "kc-client", "http://keycloak.test", restTemplate)));

        IndexController index = new IndexController();
        ReflectionTestUtils.setField(index, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(index, "identityProviders", providers);
        ReflectionTestUtils.setField(index, "createConsentRequest", CONSENT_REQUEST_URL);
        mockMvc = MockMvcBuilders.standaloneSetup(index)
                .addInterceptors(new IdentityProviderChoiceInterceptor(providers)).build();
    }

    private String startObpFlow(MockHttpSession session, String chosen, String tokenEndpoint, String clientId) throws Exception {
        server.expect(requestTo(tokenEndpoint)).andExpect(method(HttpMethod.POST))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("client_id=" + clientId)))
                .andRespond(withSuccess("{\"access_token\":\"tpp-token\"}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(CONSENT_REQUEST_URL)).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"consent_request_id\":\"request-1\"}", MediaType.APPLICATION_JSON));

        MockHttpServletRequestBuilder form = post("/request_consents_obp").session(session)
                .param("bank", "bank-1").param("time_to_live_in_seconds", "3600")
                .param("valid_from", "2026-12-02T10:00:00").param("everything_indicator", "true")
                .param("permission_routing_scheme", "").param("permission_routing_address", "")
                .param("permission_view_id", "").param("permission_routing_scheme_2", "")
                .param("permission_routing_address_2", "").param("permission_view_id_2", "");
        if (chosen != null) {
            form.param("identity_provider", chosen);
        }
        MvcResult result = mockMvc.perform(form).andReturn();
        server.verify();
        return result.getResponse().getRedirectedUrl();
    }

    @Test
    @DisplayName("without a choice the flow goes to the first provider")
    void defaultProvider() throws Exception {
        String location = startObpFlow(new MockHttpSession(), null, "http://oidc.test/token", "oidc-client");
        assertTrue(location.startsWith("http://oidc.test/auth?client_id=oidc-client&"), location);
    }

    @Test
    @DisplayName("an unknown provider in the form leaves the flow on the default")
    void unknownProvider() throws Exception {
        String location = startObpFlow(new MockHttpSession(), "nope", "http://oidc.test/token", "oidc-client");
        assertTrue(location.startsWith("http://oidc.test/auth?client_id=oidc-client&"), location);
    }

    @Test
    @DisplayName("choosing Keycloak in the form sends the token and the sign-in to Keycloak with its own client")
    void chosenProvider() throws Exception {
        MockHttpSession session = new MockHttpSession();
        String location = startObpFlow(session, "keycloak", "http://keycloak.test/token", "kc-client");
        assertTrue(location.startsWith("http://keycloak.test/auth?client_id=kc-client&"), location);

        // The choice stays for the rest of the visit: the callback and sign-out read it from the session.
        server.reset();
        location = startObpFlow(session, null, "http://keycloak.test/token", "kc-client");
        assertTrue(location.startsWith("http://keycloak.test/auth?client_id=kc-client&"), location);
    }
}
