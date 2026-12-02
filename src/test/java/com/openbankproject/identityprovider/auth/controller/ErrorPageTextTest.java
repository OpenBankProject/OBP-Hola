package com.openbankproject.identityprovider.auth.controller;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.servlet.view.InternalResourceViewResolver;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.model;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.view;

/**
 * The error page writes errorMsg into the page as markup (it carries line breaks), so text that came
 * in on a URL must reach it escaped. Otherwise a crafted link is enough to run script in Hola's page.
 */
class ErrorPageTextTest {

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        IndexController controller = new IndexController();
        ReflectionTestUtils.setField(controller, "displayStandards", "UKOpenBanking");
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setViewResolvers(new InternalResourceViewResolver("/WEB-INF/views/", ".jsp"))
                .build();
    }

    @Test
    @DisplayName("a consent_status from the callback URL is escaped in the error message")
    void consentStatusIsEscaped() throws Exception {
        mockMvc.perform(get("/main.html").param("consent_status", "<img src=x onerror=alert(1)>").param("consent_id", "c"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg",
                        "Consent was not approved. Status: &lt;img src=x onerror=alert(1)&gt;"));
    }

    @Test
    @DisplayName("error parameters on the referring URL are escaped, one per line")
    void refererErrorsAreEscaped() throws Exception {
        mockMvc.perform(get("/index").header("Referer",
                        "http://hola.test/index.html?error=access_denied&state=s&error_description=%3Cscript%3Ealert(1)%3C%2Fscript%3E"))
                .andExpect(view().name("error"))
                .andExpect(model().attribute("errorMsg",
                        "<br>error=access_denied<br>error_description=&lt;script&gt;alert(1)&lt;/script&gt;"));
    }
}
