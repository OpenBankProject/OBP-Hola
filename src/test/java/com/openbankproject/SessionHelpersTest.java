package com.openbankproject;

import com.openbankproject.identityprovider.auth.VO.SessionData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import static org.assertj.core.api.Assertions.assertThat;

/** What Hola keeps per browser session, and how the call log finds the session it belongs to. */
class SessionHelpersTest {

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("every value is kept in one object on the session and read back as it was set")
    void sessionDataRoundTrip() {
        MockHttpSession session = new MockHttpSession();
        assertThat(SessionData.isAuthenticated(session)).isFalse();
        assertThat(SessionData.hasState(session)).isFalse();
        assertThat(SessionData.hasSelectAccountIds(session)).isFalse();

        SessionData.setState(session, "state");
        SessionData.setNonce(session, "nonce");
        SessionData.setCodeVerifier(session, "verifier");
        SessionData.setCode(session, "code");
        SessionData.setIdToken(session, "id-token");
        SessionData.setAccessToken(session, "access-token");
        SessionData.setRefreshToken(session, "refresh-token");
        SessionData.setConsentId(session, "consent");
        SessionData.setConsentRequestId(session, "consent-request");
        SessionData.setApiStandard(session, "BerlinGroup");
        SessionData.setBankId(session, "bank");
        SessionData.setRecurringIndicator(session, "true");
        SessionData.setExpirationTime(session, "2027-01-31");
        SessionData.setFrequencyPerDay(session, "4");
        SessionData.setSelectAccountIds(session, new String[]{"acc-1", "acc-2"});

        assertThat(SessionData.isAuthenticated(session)).isTrue();
        assertThat(SessionData.hasState(session)).isTrue();
        assertThat(SessionData.hasSelectAccountIds(session)).isTrue();
        assertThat(SessionData.getState(session)).isEqualTo("state");
        assertThat(SessionData.getNonce(session)).isEqualTo("nonce");
        assertThat(SessionData.getCodeVerifier(session)).isEqualTo("verifier");
        assertThat(SessionData.getCode(session)).isEqualTo("code");
        assertThat(SessionData.getIdToken(session)).isEqualTo("id-token");
        assertThat(SessionData.getAccessToken(session)).isEqualTo("access-token");
        assertThat(SessionData.getRefreshToken(session)).isEqualTo("refresh-token");
        assertThat(SessionData.getConsentId(session)).isEqualTo("consent");
        assertThat(SessionData.getConsentRequestId(session)).isEqualTo("consent-request");
        assertThat(SessionData.getApiStandard(session)).isEqualTo("BerlinGroup");
        assertThat(SessionData.getBankId(session)).isEqualTo("bank");
        assertThat(SessionData.getRecurringIndicator(session)).isEqualTo("true");
        assertThat(SessionData.getExpirationTime(session)).isEqualTo("2027-01-31");
        assertThat(SessionData.getFrequencyPerDay(session)).isEqualTo("4");
        assertThat(SessionData.getSelectAccountIds(session)).containsExactly("acc-1", "acc-2");
    }

    @Test
    @DisplayName("an invalidated session starts again from nothing")
    void newSessionIsEmpty() {
        MockHttpSession session = new MockHttpSession();
        SessionData.setConsentId(session, "consent");
        session.invalidate();
        MockHttpSession next = new MockHttpSession();
        assertThat(SessionData.getConsentId(next)).isNull();
    }

    @Test
    @DisplayName("the call log key is the current request's session id, or blank outside a request or session")
    void sessionId() {
        assertThat(SessionUtils.getSessionId()).isEmpty();

        MockHttpServletRequest withoutSession = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(withoutSession));
        assertThat(SessionUtils.getSessionId()).isEmpty();
        assertThat(withoutSession.getSession(false)).as("no session is created for the log").isNull();

        MockHttpServletRequest withSession = new MockHttpServletRequest();
        withSession.setSession(new MockHttpSession(null, "session-under-test"));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(withSession));
        assertThat(SessionUtils.getSessionId()).isEqualTo("session-under-test");
    }

    @Test
    @DisplayName("log timestamps are UTC instants")
    void utcTimestamp() {
        assertThat(DateTimeUtils.printUtcDateTime()).matches("at UTC Time: \\d{4}-\\d{2}-\\d{2}T[0-9:.]+Z");
    }
}
