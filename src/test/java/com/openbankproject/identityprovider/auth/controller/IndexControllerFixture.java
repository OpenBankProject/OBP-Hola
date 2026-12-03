package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.RedisService;
import com.openbankproject.identityprovider.auth.IdentityProviderConfig;
import com.openbankproject.identityprovider.auth.IdentityProviders;
import com.openbankproject.identityprovider.auth.VO.WellKnown;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.ui.Model;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.view.InternalResourceViewResolver;

import javax.servlet.http.HttpSession;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;

import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * An IndexController configured as application.properties configures it, with OBP-API at
 * http://obp.test and the identity provider at http://idp.test, its outbound calls intercepted by
 * MockRestServiceServer and its Redis call log stubbed out. The client-credentials token is really
 * requested, so tests see that call too.
 */
final class IndexControllerFixture {
    static final String OBP = "http://obp.test";
    static final String IDP = "http://idp.test";
    static final String CLIENT_ID = "hola-client";
    static final String CLIENT_SECRET = "hola-secret";
    static final String CLIENT_TOKEN = "hola-client-token";
    static final String REDIRECT_URI = "http://hola.test/main.html";
    static final String ENCODED_REDIRECT_URI = "http%3A%2F%2Fhola.test%2Fmain.html";

    final RestTemplate restTemplate = new RestTemplate();
    final MockRestServiceServer server = MockRestServiceServer.bindTo(restTemplate).build();
    final IdentityProviderConfig provider;
    final IndexController controller = new IndexController();
    final GlobalExceptionHandler advice = new GlobalExceptionHandler();

    IndexControllerFixture() {
        WellKnown wellKnown = new WellKnown();
        wellKnown.issuer = IDP;
        wellKnown.authorizationEndpoint = IDP + "/auth";
        wellKnown.tokenEndpoint = IDP + "/token";
        wellKnown.jwksUri = IDP + "/jwks";
        provider = new IdentityProviderConfig("default", "OpenID Connect", IDP, CLIENT_ID, CLIENT_SECRET,
                null, null, REDIRECT_URI, restTemplate);
        ReflectionTestUtils.setField(provider, "openIDConfiguration", wellKnown);

        ReflectionTestUtils.setField(controller, "restTemplate", restTemplate);
        ReflectionTestUtils.setField(controller, "identityProviders", new IdentityProviders(Collections.singletonList(provider)));
        ReflectionTestUtils.setField(controller, "allScopes", new LinkedHashSet<>(Arrays.asList(
                "openid", "offline", "profile", "ReadAccountsBasic", "ReadBalances", "ReadTransactionsDetail",
                "ReadAccountsBerlinGroup", "ReadBalancesBerlinGroup", "ReadTransactionsBerlinGroup", "ObpAccountsRead")));
        ReflectionTestUtils.setField(controller, "obpBaseUrl", OBP);
        ReflectionTestUtils.setField(controller, "getBanksUrl", OBP + "/obp/v5.1.0/banks");
        ReflectionTestUtils.setField(controller, "createConsentsUrl", OBP + "/open-banking/v3.1/account-access-consents");
        ReflectionTestUtils.setField(controller, "createConsentsUrlV401", OBP + "/open-banking/v4.0.1/aisp/account-access-consents");
        ReflectionTestUtils.setField(controller, "getConsentInformationUrlV401",
                OBP + "/open-banking/v4.0.1/aisp/account-access-consents/CONSENT_ID");
        ReflectionTestUtils.setField(controller, "createBerlinGroupConsentsUrl", OBP + "/berlin-group/v1.3/consents");
        ReflectionTestUtils.setField(controller, "getConsentInformationBerlinGroup", OBP + "/berlin-group/v1.3/consents/CONSENT_ID");
        ReflectionTestUtils.setField(controller, "createConsentRequest", OBP + "/obp/v5.1.0/consumer/consent-requests");
        ReflectionTestUtils.setField(controller, "createConsentRequestVrp", OBP + "/obp/v5.1.0/consumer/vrp-consent-requests");
        ReflectionTestUtils.setField(controller, "getConsentByConsentRequestId",
                OBP + "/obp/v5.1.0/consumer/consent-requests/CONSENT_REQUEST_ID/consents");
        ReflectionTestUtils.setField(controller, "displayStandards", "UKOpenBanking,UKOpenBankingV401,BerlinGroup,OBP-API,OBP-API-VRP");
        ReflectionTestUtils.setField(controller, "buttonBackgroundColor", "#c9302c");
        ReflectionTestUtils.setField(controller, "buttonHoverBackgroundColor", "#b92c28");
        ReflectionTestUtils.setField(controller, "showBankLogo", "false");
        ReflectionTestUtils.setField(controller, "bankLogoUrl", "#");
        ReflectionTestUtils.setField(controller, "showUnhandledErrors", false);
        ReflectionTestUtils.setField(controller, "redisService", new RedisService() {
            @Override
            public void readLogFromRedis(HttpSession session, Model model) {
            }
        });
        ReflectionTestUtils.setField(advice, "obpBaseUrl", OBP);
        ReflectionTestUtils.setField(advice, "showBankLogo", "false");
        ReflectionTestUtils.setField(advice, "bankLogoUrl", "#");
    }

    /**
     * Standalone MockMvc with the application's exception advice. The view names (index_uk, main...)
     * are also request paths, so a resolver that maps them elsewhere keeps standalone setup from
     * taking a rendered view for a circular forward; the assertions are on view names and the model.
     */
    MockMvc mockMvc() {
        return MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(advice)
                .setViewResolvers(new InternalResourceViewResolver("/WEB-INF/views/", ".jsp"))
                .build();
    }

    /** The identity provider issues Hola's client-credentials token, authenticated with its secret. */
    void expectClientToken() {
        server.expect(requestTo(IDP + "/token"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().formData(clientCredentialsForm()))
                .andRespond(withSuccess("{\"access_token\":\"" + CLIENT_TOKEN + "\",\"token_type\":\"Bearer\"}",
                        MediaType.APPLICATION_JSON));
    }

    static org.springframework.util.MultiValueMap<String, String> clientCredentialsForm() {
        org.springframework.util.MultiValueMap<String, String> form = new org.springframework.util.LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", CLIENT_ID);
        form.add("client_secret", CLIENT_SECRET);
        return form;
    }

    void expectBanks() {
        server.expect(requestTo(OBP + "/obp/v5.1.0/banks"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"banks\":[{\"id\":\"zeta\",\"short_name\":\"Z\",\"full_name\":\"Zeta Bank\"},"
                        + "{\"id\":\"alpha\",\"short_name\":\"A\",\"full_name\":\"alpha bank\"}]}", MediaType.APPLICATION_JSON));
    }
}
