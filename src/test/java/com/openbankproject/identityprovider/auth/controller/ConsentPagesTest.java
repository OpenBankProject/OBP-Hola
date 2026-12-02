package com.openbankproject.identityprovider.auth.controller;

import com.openbankproject.RedisService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.ui.Model;

import javax.servlet.http.HttpSession;
import java.io.IOException;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The pages IndexController renders before any consent exists: the start page with its standards,
 * and the consent form of each standard with its banks and permission checkboxes. Which permissions
 * a form offers matters: whatever the PSU ticks is sent verbatim as the consent's permissions.
 */
class ConsentPagesTest {

    private IndexControllerFixture fixture;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        fixture = new IndexControllerFixture();
        mockMvc = fixture.mockMvc();
    }

    @Test
    @DisplayName("the start page offers each configured standard and the page styling")
    void startPage() throws Exception {
        for (String path : new String[]{"/", "/index", "/index.html"}) {
            mockMvc.perform(get(path))
                    .andExpect(view().name("index"))
                    .andExpect(model().attribute("displayStandards",
                            new String[]{"UKOpenBanking", "UKOpenBankingV401", "BerlinGroup", "OBP-API", "OBP-API-VRP"}))
                    .andExpect(model().attribute("buttonBackgroundColor", "#c9302c"))
                    .andExpect(model().attribute("obpBaseUrl", IndexControllerFixture.OBP));
        }
    }

    @Test
    @DisplayName("with display_standards empty the start page shows the setting to make, not an empty page")
    void startPageWithoutStandards() throws Exception {
        ReflectionTestUtils.setField(fixture.controller, "displayStandards", " ");
        mockMvc.perform(get("/"))
                .andExpect(model().attribute("displayStandards",
                        new String[]{"display_standards=UKOpenBanking,UKOpenBankingV401,BerlinGroup,OBP-API,OBP-API-VRP"}));
    }

    @Test
    @DisplayName("a referring page without an error, or an unreadable one, leaves the start page as it is")
    void refererWithoutError() throws Exception {
        mockMvc.perform(get("/").header("Referer", "http://hola.test/main.html?state=s")).andExpect(view().name("index"));
        mockMvc.perform(get("/").header("Referer", "not a url")).andExpect(view().name("index"));
        mockMvc.perform(get("/").header("Referer", "http://hola.test/main.html")).andExpect(view().name("index"));
    }

    @Test
    @DisplayName("an error the provider sent back on the referring page is shown instead of the start page")
    void refererWithError() throws Exception {
        mockMvc.perform(get("/").header("Referer", "http://hola.test/?error=access_denied"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "<br>error=access_denied"));
    }

    @Test
    @DisplayName("the UK forms offer only UK permission codes: no OIDC scope, no Berlin Group or OBP code")
    void ukFormsOfferUkPermissionsOnly() throws Exception {
        for (String path : new String[]{"/index_uk", "/index_uk.html", "/index_uk4", "/index_uk4.html"}) {
            fixture.server.reset();
            fixture.expectBanks();
            MvcResult result = mockMvc.perform(get(path))
                    .andExpect(model().attribute("consents",
                            new String[]{"ReadAccountsBasic", "ReadBalances", "ReadTransactionsDetail"}))
                    .andReturn();
            assertThat(result.getModelAndView().getViewName()).isEqualTo(path.startsWith("/index_uk4") ? "index_uk4" : "index_uk");
            assertThat(bankIds(result)).containsExactly("alpha", "zeta");
            fixture.server.verify();
        }
    }

    @Test
    @DisplayName("the Berlin Group form offers the Berlin Group permissions and the sorted banks")
    void berlinGroupForm() throws Exception {
        fixture.expectBanks();
        MvcResult result = mockMvc.perform(get("/index_bg"))
                .andExpect(view().name("index_bg"))
                .andExpect(model().attribute("consents",
                        new String[]{"ReadAccountsBerlinGroup", "ReadBalancesBerlinGroup", "ReadTransactionsBerlinGroup"}))
                .andExpect(model().attributeDoesNotExist("errorMsg"))
                .andReturn();
        assertThat(bankIds(result)).containsExactly("alpha", "zeta");
    }

    @Test
    @DisplayName("the Berlin Group form explains an OBP-API refusal of the bank list")
    void berlinGroupFormWhenBanksAreRefused() throws Exception {
        fixture.server.expect(requestTo(IndexControllerFixture.OBP + "/obp/v5.1.0/banks"))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"message\":\"down\"}"));
        mockMvc.perform(get("/index_bg"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "External service error: 503 SERVICE_UNAVAILABLE - {\"message\":\"down\"}"));
    }

    @Test
    @DisplayName("the Berlin Group form stays up, with the reason, when there are no banks or OBP-API is unreachable")
    void berlinGroupFormWithoutBanks() throws Exception {
        fixture.server.expect(requestTo(IndexControllerFixture.OBP + "/obp/v5.1.0/banks"))
                .andRespond(withSuccess("{\"banks\":[]}", MediaType.APPLICATION_JSON));
        mockMvc.perform(get("/index_bg"))
                .andExpect(view().name("index_bg"))
                .andExpect(model().attribute("errorMsg", "Failed to retrieve bank data."));

        fixture.server.reset();
        fixture.server.expect(requestTo(IndexControllerFixture.OBP + "/obp/v5.1.0/banks"))
                .andRespond(withException(new IOException("Connection refused")));
        mockMvc.perform(get("/index_bg"))
                .andExpect(view().name("index_bg"))
                .andExpect(model().attribute("errorMsg", containsString("Connection refused")));
    }

    @Test
    @DisplayName("an unexpected failure while building the Berlin Group form is shown on the error page")
    void berlinGroupFormUnexpectedFailure() throws Exception {
        fixture.expectBanks();
        ReflectionTestUtils.setField(fixture.controller, "redisService", new RedisService() {
            @Override
            public void readLogFromRedis(HttpSession session, Model model) {
                throw new IllegalStateException("log unreadable");
            }
        });
        mockMvc.perform(get("/index_bg"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "An unexpected error occurred: log unreadable"));
    }

    @Test
    @DisplayName("the OBP and VRP forms offer only the configured OBP scopes, and the consents page lists the banks")
    void obpForms() throws Exception {
        for (String path : new String[]{"/index_obp", "/index_obp_vrp"}) {
            fixture.server.reset();
            fixture.expectBanks();
            mockMvc.perform(get(path))
                    .andExpect(view().name(path.substring(1)))
                    .andExpect(model().attribute("consents", new String[]{"ObpAccountsRead"}));
            fixture.server.verify();
        }
        fixture.server.reset();
        fixture.expectBanks();
        MvcResult result = mockMvc.perform(get("/consents")).andExpect(view().name("consents")).andReturn();
        assertThat(bankIds(result)).containsExactly("alpha", "zeta");
    }

    @Test
    @DisplayName("a consent form whose bank list cannot be read shows the error page, with or without details")
    void formWithoutBankList() throws Exception {
        fixture.server.expect(requestTo(IndexControllerFixture.OBP + "/obp/v5.1.0/banks"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        mockMvc.perform(get("/index_uk4"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", "Internal Server Error"));

        ReflectionTestUtils.setField(fixture.advice, "showUnhandledErrors", true);
        fixture.server.reset();
        fixture.server.expect(requestTo(IndexControllerFixture.OBP + "/obp/v5.1.0/banks"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        mockMvc.perform(get("/index_uk4"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg", containsString("500 Internal Server Error")));
    }

    @SuppressWarnings("unchecked")
    private static List<String> bankIds(MvcResult result) {
        List<Object> banks = (List<Object>) result.getModelAndView().getModel().get("banks");
        return banks.stream().map(bank -> (String) ReflectionTestUtils.getField(bank, "id")).collect(Collectors.toList());
    }
}
