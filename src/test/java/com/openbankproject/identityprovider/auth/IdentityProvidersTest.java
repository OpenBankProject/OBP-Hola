package com.openbankproject.identityprovider.auth;

import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.openbankproject.identityprovider.auth.controller.IdentityProviderSelectionController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.util.Collections;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Which identity provider Hola signs in with: the oauth2.* settings alone give one provider and no
 * choice; oauth2.providers lists several, the visitor picks one, and the pick sticks to the session.
 */
class IdentityProvidersTest {
    private static final String OIDC = "https://oidc.test/obp-oidc";
    private static final String KEYCLOAK = "https://keycloak.test/realms/obp";

    private static MockRestServiceServer expectWellKnown(RestTemplate restTemplate, String... issuers) {
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        for (String issuer : issuers) {
            server.expect(requestTo(issuer + "/.well-known/openid-configuration"))
                    .andRespond(withSuccess("{\"issuer\":\"" + issuer + "\",\"authorization_endpoint\":\"" + issuer
                            + "/auth\",\"token_endpoint\":\"" + issuer + "/token\"}", MediaType.APPLICATION_JSON));
        }
        return server;
    }

    private static MockEnvironment twoProviders() {
        return new MockEnvironment()
                .withProperty("oauth2.redirect_uri", "https://hola.test/main.html")
                .withProperty("oauth2.providers", "obp-oidc, keycloak")
                .withProperty("oauth2.provider.obp-oidc.name", "OBP OpenID Connect")
                .withProperty("oauth2.provider.obp-oidc.public_url", OIDC)
                .withProperty("oauth2.provider.obp-oidc.client_id", "oidc-client")
                .withProperty("oauth2.provider.obp-oidc.client_secret", "oidc-secret")
                .withProperty("oauth2.provider.keycloak.name", "Keycloak")
                .withProperty("oauth2.provider.keycloak.public_url", KEYCLOAK)
                .withProperty("oauth2.provider.keycloak.client_id", "kc-client")
                .withProperty("oauth2.provider.keycloak.client_secret", "kc-secret")
                .withProperty("oauth2.provider.keycloak.redirect_uri", "https://hola.test/other.html");
    }

    @Test
    @DisplayName("the plain oauth2.* settings make one provider, so there is nothing to choose")
    void singleProvider() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        expectWellKnown(restTemplate, OIDC);
        IdentityProviders providers = new IdentityProviders(new MockEnvironment()
                .withProperty("oauth2.public_url", OIDC)
                .withProperty("oauth2.client_id", "hola")
                .withProperty("oauth2.client_secret", "secret")
                .withProperty("oauth2.redirect_uri", "https://hola.test/main.html"), restTemplate);

        assertFalse(providers.isChoice());
        assertEquals(1, providers.all().size());
        assertEquals("hola", providers.current().getClientId());
        assertEquals("https://hola.test/main.html", providers.current().getRedirectUri());
        assertEquals(OIDC + "/auth", providers.current().wellKnown().getAuthorizationEndpoint());
    }

    @Test
    @DisplayName("a single provider that cannot be reached stops Hola from starting, as before")
    void singleProviderMustAnswer() {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer.bindTo(restTemplate).build()
                .expect(requestTo(OIDC + "/.well-known/openid-configuration")).andRespond(withServerError());
        assertThrows(RuntimeException.class, () -> new IdentityProviders(new MockEnvironment()
                .withProperty("oauth2.public_url", OIDC).withProperty("oauth2.client_id", "hola")
                .withProperty("oauth2.client_secret", "secret"), restTemplate));
    }

    @Test
    @DisplayName("each listed provider has its own client, secret and redirect URI; the first is the default")
    void severalProviders() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        expectWellKnown(restTemplate, OIDC, KEYCLOAK);
        IdentityProviders providers = new IdentityProviders(twoProviders(), restTemplate);

        assertTrue(providers.isChoice());
        assertEquals("obp-oidc", providers.getDefault().getId());
        assertEquals("OBP OpenID Connect", providers.get("obp-oidc").getName());
        assertEquals("oidc-client", providers.get("obp-oidc").getClientId());
        assertEquals("https://hola.test/main.html", providers.get("obp-oidc").getRedirectUri());
        assertEquals("kc-client", providers.get("keycloak").getClientId());
        assertEquals("https://hola.test/other.html", providers.get("keycloak").getRedirectUri());
        assertEquals(KEYCLOAK + "/token", providers.get("keycloak").wellKnown().getTokenEndpoint());
    }

    @Test
    @DisplayName("the visitor's choice is kept in the session; before a choice and for an unknown id the default applies")
    void choiceSticksToSession() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        expectWellKnown(restTemplate, OIDC, KEYCLOAK);
        IdentityProviders providers = new IdentityProviders(twoProviders(), restTemplate);
        MockHttpSession session = new MockHttpSession();

        assertEquals("obp-oidc", providers.current(session).getId());
        assertTrue(providers.select(session, "keycloak"));
        assertEquals("keycloak", providers.current(session).getId());
        assertFalse(providers.select(session, "no-such-provider"));
        assertEquals("keycloak", providers.current(session).getId());
        assertEquals("obp-oidc", providers.current(new MockHttpSession()).getId()); // another visitor
        assertEquals("obp-oidc", providers.current(null).getId());
    }

    @Test
    @DisplayName("with several providers one being down at startup does not stop Hola; it is used once it answers")
    void providerDownAtStartup() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
        server.expect(requestTo(OIDC + "/.well-known/openid-configuration")).andRespond(withServerError());
        server.expect(requestTo(KEYCLOAK + "/.well-known/openid-configuration")).andRespond(withSuccess(
                "{\"issuer\":\"" + KEYCLOAK + "\"}", MediaType.APPLICATION_JSON));
        IdentityProviders providers = new IdentityProviders(twoProviders(), restTemplate);

        assertTrue(providers.get("keycloak").isAvailable());
        assertFalse(providers.get("obp-oidc").isAvailable());
        assertThrows(IllegalStateException.class, () -> providers.get("obp-oidc").wellKnown());
    }

    @Test
    @DisplayName("a provider without exactly one client credential is refused at startup")
    void credentialsAreChecked() {
        MockEnvironment env = twoProviders().withProperty("oauth2.provider.keycloak.client_secret", "");
        assertThrows(IllegalStateException.class, () -> new IdentityProviders(env, new RestTemplate()));
    }

    @Test
    @DisplayName("the JWKS endpoint serves the keys of every provider that signs with a key")
    void jwksCoversAllProviders() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        expectWellKnown(restTemplate, OIDC, KEYCLOAK);
        String key = new ECKeyGenerator(Curve.P_256).keyID("kc-key").generate().toJSONString();
        MockEnvironment env = twoProviders()
                .withProperty("oauth2.provider.keycloak.client_secret", "")
                .withProperty("oauth2.provider.keycloak.jwk_private_key", key);
        IdentityProviders providers = new IdentityProviders(env, restTemplate);

        Map<String, Object> jwks = providers.publicJwkSet();
        List<?> keys = (List<?>) jwks.get("keys");
        assertEquals(1, keys.size());
        assertEquals("kc-key", ((Map<?, ?>) keys.get(0)).get("kid"));
        assertFalse(((Map<?, ?>) keys.get(0)).containsKey("d"), "the private part must not be served");
    }

    @Test
    @DisplayName("the selector only offers choices when there is more than one provider")
    void selectorOptions() throws Exception {
        RestTemplate restTemplate = new RestTemplate();
        expectWellKnown(restTemplate, OIDC, KEYCLOAK);
        IdentityProviderSelectionController controller = new IdentityProviderSelectionController();
        org.springframework.test.util.ReflectionTestUtils.setField(controller, "identityProviders",
                new IdentityProviders(twoProviders(), restTemplate));
        MockHttpSession session = new MockHttpSession();

        List<IdentityProviderSelectionController.Option> options = controller.identityProviderOptions(session);
        assertEquals(2, options.size());
        assertTrue(options.get(0).isSelected());
        assertTrue(options.get(0).isAvailable());

        assertEquals("redirect:/index_uk4", controller.select("keycloak", "/index_uk4", session));
        options = controller.identityProviderOptions(session);
        assertFalse(options.get(0).isSelected());
        assertTrue(options.get(1).isSelected());

        IdentityProviderSelectionController single = new IdentityProviderSelectionController();
        org.springframework.test.util.ReflectionTestUtils.setField(single, "identityProviders",
                new IdentityProviders(Collections.singletonList(new IdentityProviderConfig())));
        assertTrue(single.identityProviderOptions(session).isEmpty());
    }

    @Test
    @DisplayName("after choosing, only a path on this server is ever redirected to")
    void returnPathIsLocal() {
        assertEquals("/index_uk4", IdentityProviderSelectionController.safeLocalPath("/index_uk4"));
        assertEquals("/", IdentityProviderSelectionController.safeLocalPath(null));
        assertEquals("/", IdentityProviderSelectionController.safeLocalPath("https://evil.example/"));
        assertEquals("/", IdentityProviderSelectionController.safeLocalPath("//evil.example/"));
        assertEquals("/", IdentityProviderSelectionController.safeLocalPath("/\\evil.example"));
        assertEquals("/", IdentityProviderSelectionController.safeLocalPath("/x\r\nSet-Cookie: a=b"));
        assertEquals("/", IdentityProviderSelectionController.safeLocalPath("index"));
    }
}
