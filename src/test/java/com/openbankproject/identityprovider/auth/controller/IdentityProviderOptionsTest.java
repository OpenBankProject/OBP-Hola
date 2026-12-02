package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import com.openbankproject.identityprovider.auth.VO.SessionData;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

/**
 * The "Sign in with" choices are only for the consent pages. Building them asks every provider whether
 * it is reachable, which can mean a discovery request, so the JSON calls the page script makes must
 * not pay for it.
 */
class IdentityProviderOptionsTest {

    private RestTemplate discovery;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() throws Exception {
        discovery = mock(RestTemplate.class);
        IdentityProviderConfig reachable = provider("obp-oidc", new WellKnown());
        IdentityProviderConfig down = provider("keycloak", null); // asked again whenever it is offered
        IdentityProviders providers = new IdentityProviders(Arrays.asList(reachable, down));

        IdentityProviderOptions options = new IdentityProviderOptions();
        ReflectionTestUtils.setField(options, "identityProviders", providers);

        OtherController other = new OtherController();
        ReflectionTestUtils.setField(other, "identityProviders", providers);
        ReflectionTestUtils.setField(other, "restTemplate", mock(RestTemplate.class));
        IndexController tokens = mock(IndexController.class);
        when(tokens.getClientCredentialsToken()).thenReturn("hola-token");
        ReflectionTestUtils.setField(other, "indexController", tokens);

        mockMvc = MockMvcBuilders.standaloneSetup(other).setControllerAdvice(options).build();
    }

    private IdentityProviderConfig provider(String id, WellKnown loaded) {
        IdentityProviderConfig provider = new IdentityProviderConfig();
        ReflectionTestUtils.setField(provider, "id", id);
        ReflectionTestUtils.setField(provider, "name", id);
        ReflectionTestUtils.setField(provider, "clientId", id + "-client");
        ReflectionTestUtils.setField(provider, "wellKnownUrl", "http://" + id + ".test/.well-known/openid-configuration");
        ReflectionTestUtils.setField(provider, "restTemplate", discovery);
        ReflectionTestUtils.setField(provider, "openIDConfiguration", loaded);
        return provider;
    }

    @Test
    @DisplayName("a JSON call does not build the sign-in choices, so it never waits on a provider's discovery")
    void jsonCallsDoNotAskTheProviders() throws Exception {
        MockHttpSession session = new MockHttpSession();
        SessionData.setConsentId(session, "consent-1");

        mockMvc.perform(get("/account_bg").session(session));

        verify(discovery, never()).getForObject(anyString(), eq(WellKnown.class));
        verify(discovery, never()).getForObject(anyString(), eq(WellKnown.class), any(Object[].class));
    }
}
