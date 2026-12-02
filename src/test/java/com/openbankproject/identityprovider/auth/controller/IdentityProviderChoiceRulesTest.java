package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;
import java.util.Collections;

import static org.assertj.core.api.Assertions.assertThat;

/** When the "Sign in with" choice is taken from a request, and when the dialog offers one at all. */
class IdentityProviderChoiceRulesTest {

    private static IdentityProviderConfig provider(String id) {
        return new IdentityProviderConfig(id, id, "http://" + id + ".test", "hola", "secret", null, null,
                "http://hola.test/main.html", new RestTemplate());
    }

    private final IdentityProviders two = new IdentityProviders(Arrays.asList(provider("oidc"), provider("kc")));

    private MockHttpServletRequest request(String method, String chosen, MockHttpSession session) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/request_consents_obp");
        request.setSession(session);
        if (chosen != null) {
            request.addParameter(IdentityProviderChoiceInterceptor.PARAMETER, chosen);
        }
        return request;
    }

    @Test
    @DisplayName("only a submitted form changes the provider: a link or page load carrying the parameter does not")
    void onlyPostsChoose() {
        IdentityProviderChoiceInterceptor interceptor = new IdentityProviderChoiceInterceptor(two);
        MockHttpSession session = new MockHttpSession();

        assertThat(interceptor.preHandle(request("GET", "kc", session), new MockHttpServletResponse(), null)).isTrue();
        assertThat(two.current(session).getId()).isEqualTo("oidc");

        interceptor.preHandle(request("POST", null, session), new MockHttpServletResponse(), null);
        assertThat(two.current(session).getId()).isEqualTo("oidc");

        interceptor.preHandle(request("post", "kc", session), new MockHttpServletResponse(), null);
        assertThat(two.current(session).getId()).isEqualTo("kc");
    }

    @Test
    @DisplayName("with a single provider the parameter is ignored and nothing is put in the session")
    void singleProviderIgnoresTheChoice() {
        IdentityProviders one = new IdentityProviders(Collections.singletonList(provider("oidc")));
        MockHttpSession session = new MockHttpSession();
        new IdentityProviderChoiceInterceptor(one).preHandle(request("POST", "kc", session), new MockHttpServletResponse(), null);
        assertThat(Collections.list(session.getAttributeNames())).isEmpty();
        assertThat(one.current(session).getId()).isEqualTo("oidc");
    }

    @Test
    @DisplayName("the dialog offers nothing without providers or with one, and marks the chosen one among several")
    void options() {
        IdentityProviderOptions options = new IdentityProviderOptions();
        assertThat(options.identityProviderOptions(new MockHttpSession())).isEmpty();

        ReflectionTestUtils.setField(options, "identityProviders", new IdentityProviders(Collections.singletonList(provider("oidc"))));
        assertThat(options.identityProviderOptions(new MockHttpSession())).isEmpty();

        IdentityProviderConfig down = provider("kc");
        ReflectionTestUtils.setField(down, "lastFailedFetch", System.currentTimeMillis());
        IdentityProviderConfig up = provider("oidc");
        ReflectionTestUtils.setField(up, "openIDConfiguration", new com.openbankproject.identityprovider.auth.VO.WellKnown());
        IdentityProviders providers = new IdentityProviders(Arrays.asList(up, down));
        ReflectionTestUtils.setField(options, "identityProviders", providers);
        MockHttpSession session = new MockHttpSession();
        providers.select(session, "kc");

        java.util.List<IdentityProviderOptions.Option> offered = options.identityProviderOptions(session);
        assertThat(offered).extracting(IdentityProviderOptions.Option::getId).containsExactly("oidc", "kc");
        assertThat(offered).extracting(IdentityProviderOptions.Option::isAvailable).containsExactly(true, false);
        assertThat(offered).extracting(IdentityProviderOptions.Option::isSelected).containsExactly(false, true);
        assertThat(offered.get(1).getName()).isEqualTo("kc");
    }
}
