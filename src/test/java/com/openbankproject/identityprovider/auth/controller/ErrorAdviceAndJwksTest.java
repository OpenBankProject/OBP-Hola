package com.openbankproject.identityprovider.auth.controller;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.ui.ExtendedModelMap;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.UnsatisfiedServletRequestParameterException;
import org.springframework.web.client.RestTemplate;

import java.util.Arrays;
import java.util.Collections;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The error page every unhandled failure ends on, and the public key set served to providers. */
class ErrorAdviceAndJwksTest {

    private GlobalExceptionHandler advice(boolean showUnhandledErrors) {
        GlobalExceptionHandler advice = new GlobalExceptionHandler();
        ReflectionTestUtils.setField(advice, "obpBaseUrl", "http://obp.test");
        ReflectionTestUtils.setField(advice, "showBankLogo", "true");
        ReflectionTestUtils.setField(advice, "bankLogoUrl", "http://bank.test/logo.png");
        ReflectionTestUtils.setField(advice, "showUnhandledErrors", showUnhandledErrors);
        return advice;
    }

    @Test
    @DisplayName("an unhandled failure shows Internal Server Error, or the failure with show_unhandled_errors, with the page's branding")
    void unhandled() {
        ExtendedModelMap model = new ExtendedModelMap();
        assertThat(advice(false).handleUnhandled(new IllegalStateException("boom"), model)).isEqualTo("error");
        assertThat(model.get("errorMsg")).isEqualTo("Internal Server Error");
        assertThat(model.get("obpBaseUrl")).isEqualTo("http://obp.test");
        assertThat(model.get("showBankLogo")).isEqualTo("true");
        assertThat(model.get("bankLogoUrl")).isEqualTo("http://bank.test/logo.png");

        ExtendedModelMap shown = new ExtendedModelMap();
        advice(true).handleUnhandled(new IllegalStateException("boom"), shown);
        assertThat(shown.get("errorMsg")).isEqualTo("java.lang.IllegalStateException: boom");
    }

    @Test
    @DisplayName("a missing form field is named, and a form that matches no handler explains the checkboxes")
    void formErrors() {
        ExtendedModelMap missing = new ExtendedModelMap();
        assertThat(advice(false).handleMissingServletRequestParameter(
                new MissingServletRequestParameterException("bank", "String"), missing)).isEqualTo("error");
        assertThat(missing.get("errorMsg")).isEqualTo("The form is missing a required field: bank.");

        ExtendedModelMap unsatisfied = new ExtendedModelMap();
        advice(false).handleUnsatisfiedServletRequestParameter(new UnsatisfiedServletRequestParameterException(
                new String[]{"consents"}, Collections.<String, String[]>emptyMap()), unsatisfied);
        assertThat((String) unsatisfied.get("errorMsg")).contains("consents", "make sure at least one is selected");
        assertThat(unsatisfied.get("obpBaseUrl")).isEqualTo("http://obp.test");
    }

    @Test
    @DisplayName("the JWK set holds the public half of each provider's private_key_jwt key, and nothing for a secret")
    void jwks() throws Exception {
        ECKey key = new ECKeyGenerator(Curve.P_256).keyID("hola-key").generate();
        IdentityProviderConfig withKey = new IdentityProviderConfig("kc", "Keycloak", "http://idp.test", "hola", null,
                key.toJSONString(), "ES256", "http://hola.test/main.html", new RestTemplate());
        ReflectionTestUtils.invokeMethod(withKey, "validate");
        IdentityProviderConfig withSecret = new IdentityProviderConfig("oidc", "OBP-OIDC", "http://oidc.test", "hola",
                "secret", null, null, "http://hola.test/main.html", new RestTemplate());

        JwksController controller = new JwksController();
        ReflectionTestUtils.setField(controller, "identityProviders", new IdentityProviders(Arrays.asList(withKey, withSecret)));
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(controller).build();
        mockMvc.perform(get("/.well-known/jwks.json"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.keys", hasSize(1)))
                .andExpect(jsonPath("$.keys[0].kid").value("hola-key"))
                .andExpect(jsonPath("$.keys[0].x").value(key.getX().toString()))
                .andExpect(jsonPath("$.keys[0].d").doesNotExist());

        ReflectionTestUtils.setField(controller, "identityProviders",
                new IdentityProviders(Collections.singletonList(withSecret)));
        Map<String, Object> empty = controller.jwks();
        assertThat((java.util.List<?>) empty.get("keys")).isEmpty();
    }
}
